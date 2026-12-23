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
import com.wikantik.http.mvc.HttpController;
import com.wikantik.rest.CapabilitiesResource;
import com.wikantik.rest.ObsidianImportResource;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.ConfigurableWebApplicationContext;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * When controllers come and go: at their first request, after the engine, and away again before it. The engine is started
 * and stopped by a listener of the servlet context.
 */
class ControllerLifecycleTest {

    @Test
    void theContainerAloneCreatesNone( @TempDir final Path base ) {
        try ( BareContainer container = BareContainer.start( base ) ) {
            assertEquals( Set.of(), created( container.application() ) );
        }
    }

    @Test
    void theyAreCreatedAtTheFirstRequestAndDestroyedBeforeTheEngineStops( @TempDir final Path base ) throws Exception {
        final Set< String > leftWhenTheEngineStops = new TreeSet<>( Set.of( "the listener was not called" ) );
        final ConfigurableWebApplicationContext[] application = new ConfigurableWebApplicationContext[ 1 ];
        final TestEngine engine = TestEngine.build();
        try {
            try ( ServedWiki wiki = ServedWiki.start( base, engine, context -> context.addListener( new ServletContextListener() {
                @Override
                public void contextDestroyed( final ServletContextEvent event ) {
                    leftWhenTheEngineStops.clear();
                    leftWhenTheEngineStops.addAll( created( application[ 0 ] ) );
                }
            } ) ) ) {
                application[ 0 ] = wiki.application();
                // It clears what an import left behind, so it does not wait for a request.
                assertEquals( Set.of( ObsidianImportResource.class.getName() ), created( wiki.application() ) );
                for ( int i = 0; i < 2; i++ ) {
                    assertEquals( 200, RawHttp.send( wiki.port(), "GET /api/capabilities HTTP/1.1", List.of(), null ).status() );
                }
                assertEquals( Set.of( ObsidianImportResource.class.getName(), CapabilitiesResource.class.getName() ),
                        created( wiki.application() ) );
            }
            assertEquals( Set.of(), leftWhenTheEngineStops );
        } finally {
            engine.stop();
        }
    }

    private static final CountDownLatch BEGUN = new CountDownLatch( 1 );
    private static final List< String > ORDER = new CopyOnWriteArrayList<>();

    @RestController
    @RequestMapping( "/slow" )
    static class Slow extends HttpController implements DisposableBean {
        @GetMapping
        protected void doGet( final HttpServletRequest request, final HttpServletResponse response ) {
            BEGUN.countDown();
            LockSupport.parkNanos( TimeUnit.MINUTES.toNanos( 1 ) ); // until the container has waited long enough
            ORDER.add( Thread.interrupted() ? "interrupted" : "not interrupted" );
            LockSupport.parkNanos( TimeUnit.MILLISECONDS.toNanos( 500 ) ); // tidies up
            ORDER.add( "request done" );
        }

        @Override
        public void destroy() {
            ORDER.add( "destroyed" );
        }
    }

    @Test
    void aControllerIsNotDestroyedUnderARunningRequest( @TempDir final Path base ) throws Exception {
        try ( ServedWiki wiki = ServedWiki.start( base, null, context -> { }, Slow.class ) ) {
            final int port = wiki.port();
            Thread.ofVirtual().start( () -> assertDoesNotThrow(
                    () -> RawHttp.send( port, "GET /slow HTTP/1.1", List.of(), null ) ) );
            assertTrue( BEGUN.await( 10, TimeUnit.SECONDS ) );
        }
        assertEquals( List.of( "interrupted", "request done", "destroyed" ), ORDER );
    }

    private static Set< String > created( final ConfigurableWebApplicationContext application ) {
        final ConfigurableListableBeanFactory beans = application.getBeanFactory();
        final Set< String > found = new TreeSet<>();
        for ( final String name : beans.getBeanDefinitionNames() ) {
            if ( beans.containsSingleton( name ) && beans.findAnnotationOnBean( name, RestController.class, false ) != null ) {
                found.add( beans.getSingleton( name ).getClass().getName() );
            }
        }
        return found;
    }
}
