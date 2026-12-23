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
package com.wikantik;

import com.wikantik.api.core.Engine;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.ReferenceManager;
import com.wikantik.auth.AbstractJDBCDatabase;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.audit.AuditService;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import com.wikantik.search.hybrid.ChunkVectorIndex;
import com.wikantik.search.hybrid.InMemoryChunkVectorIndex;
import com.wikantik.search.SearchManager;
import jakarta.servlet.ServletContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.support.GenericApplicationContext;

import javax.naming.Context;
import javax.naming.InitialContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An engine inside a Spring application: its services are the application's beans, a bean created afterwards gets them
 * through its constructor, and closing the application leaves stopping the engine to the engine.
 */
class EngineBeansTest {

    private final List< WikiEngine > started = new ArrayList<>();

    /** Starts an engine where Spring Boot does: while the web server starts, before the application's own beans are created. */
    private static final class Application extends GenericApplicationContext {

        private final Properties props;
        private WikiEngine engine;

        Application( final Properties props, final Class< ? >... controllers ) {
            this.props = props;
            // As in Spring Boot.
            setAllowBeanDefinitionOverriding( false );
            setAllowCircularReferences( false );
            for ( final Class< ? > controller : controllers ) {
                registerBean( controller );
            }
        }

        @Override
        protected void onRefresh() {
            final ServletContext context = HttpMockFactory.createServletContext( "engine-beans" );
            context.setAttribute( "org.springframework.web.context.WebApplicationContext.ROOT", this );
            engine = WikiEngine.getInstance( context, props );
        }
    }

    /** Takes what a controller of the wiki takes. */
    record PageController( Engine engine, WikiEngine wikiEngine, PageManager pages ) {
    }

    record BundleController( Engine engine, PageManager pages, WikiSubsystems subsystems, AuditService audit ) {
    }

    private static Properties props( final String label ) {
        final Properties props = TestEngine.getTestProperties();
        final String suffix = "beans-" + label + "-" + System.nanoTime();
        props.setProperty( "wikantik.fileSystemProvider.pageDir", "target/" + suffix + "/pages" );
        props.setProperty( "wikantik.basicAttachmentProvider.storageDir", "target/" + suffix + "/attachments" );
        props.setProperty( "wikantik.workDir", "target/" + suffix + "/work" );
        props.put( AuthenticationManager.PROP_LOGIN_THROTTLING, "false" );
        return props;
    }

    private Application start( final String label, final Class< ? >... controllers ) {
        final Application application = new Application( props( label ), controllers );
        application.refresh();
        started.add( application.engine );
        return application;
    }

    @AfterEach
    void stop() {
        started.forEach( WikiEngine::stop );
    }

    @Test
    void aControllerGetsTheEngineAndItsManagersThroughTheConstructor() {
        final Application application = start( "controller", PageController.class );
        final PageController controller = application.getBean( PageController.class );
        assertSame( application.engine, controller.engine() );
        assertSame( application.engine, controller.wikiEngine() );
        assertSame( application.engine.getManager( PageManager.class ), controller.pages() );
        assertNotNull( controller.pages() );
        assertSame( application.engine, application.getBean( "wikiEngine" ) );
    }

    @Test
    void everyServiceIsTheOnlyBeanOfItsTypeEvenIfAnotherOneIsItsInstance() {
        final Application application = start( "unique" );
        final InMemoryChunkVectorIndex index = Mockito.mock( InMemoryChunkVectorIndex.class );
        application.engine.setManager( InMemoryChunkVectorIndex.class, index );
        application.engine.setChunkVectorIndex( index );
        assertSame( index, application.getBean( ChunkVectorIndex.class ) );
        assertSame( index, application.getBean( InMemoryChunkVectorIndex.class ) );
        assertTrue( servicesFoundByType( application ) > 22 );
    }

    /** Asks for each service by its type, as injection does, and compares it with the engine's own lookup. */
    private static int servicesFoundByType( final Application application ) {
        int found = 0;
        for ( final String name : application.getBeanDefinitionNames() ) {
            final Class< ? > type = application.getType( name );
            if ( type != null && type.getName().equals( name ) && type.getNestHost() != EngineBeansTest.class ) {
                final Object service = application.engine.serviceRegistry().get( type );
                assertNotNull( service, name );
                assertSame( service, application.getBean( type ), name );
                found++;
            }
        }
        return found;
    }

    @Test
    void engineOnesSwapDoesNotReachEngineTwo() {
        final Application one = start( "one" );
        final Application two = start( "two" );
        final TestEngine alone = TestEngine.build();
        started.add( alone );
        assertNotSame( one.engine.getManager( PageManager.class ), two.engine.getManager( PageManager.class ) );
        assertNotSame( one.getBean( PageManager.class ), two.getBean( PageManager.class ) );

        final PageManager ofTwo = two.engine.getManager( PageManager.class );
        final PageManager ofAlone = alone.getManager( PageManager.class );
        final PageManager replacement = Mockito.mock( PageManager.class );
        one.engine.setManager( PageManager.class, replacement );
        assertSame( replacement, one.engine.getManager( PageManager.class ) );
        assertSame( replacement, one.getBean( PageManager.class ) );
        assertSame( replacement, one.engine.getPageSubsystem().pages(), "the snapshot is rebuilt" );
        assertSame( ofTwo, two.engine.getManager( PageManager.class ) );
        assertSame( ofAlone, alone.getManager( PageManager.class ) );
    }

    @Test
    void aServiceTakenAwayIsNeitherFoundNorCreatedAgain() {
        final Application application = start( "taken" );
        application.engine.setManager( SearchManager.class, null );
        assertNull( application.engine.getManager( SearchManager.class ) );
        assertNull( application.getBeanProvider( SearchManager.class ).getIfAvailable() );
        assertNull( application.engine.getManager( SearchManager.class ) );
    }

    @Test
    void closingTheApplicationClosesNothingAndStoppingTheEngineClosesEachServiceOnceInOrder() throws Exception {
        final Application application = start( "close" );
        final WikiEngine engine = application.engine;
        final List< String > closed = EngineShutdownOrderTest.standIns( engine );

        application.close();
        assertEquals( List.of(), closed, "Spring closes no service" );
        assertNotNull( engine.getManager( ReferenceManager.class ), "the services are still there for the stop" );

        engine.shutdown();
        assertEquals( EngineShutdownOrderTest.ORDER, closed );
    }

    @Test
    @RequiresPostgres
    void withADatabaseEverythingTheWiringMakesIsABeanToo() throws Exception {
        PostgresTestDb.truncate( "comment_mentions", "comments", "comment_threads", "page_owners" );
        TestJNDIContext.reset();
        TestJNDIContext.initialize();
        final Context environment = new TestJNDIContext();
        environment.bind( AbstractJDBCDatabase.DEFAULT_DATASOURCE, PostgresTestDb.createDataSource() );
        new InitialContext().bind( "java:comp/env", environment );
        try {
            final Application application = start( "database", BundleController.class );
            final BundleController controller = application.getBean( BundleController.class );
            final WikiEngine engine = application.engine;
            assertSame( engine.getManager( PageManager.class ), controller.pages() );
            assertSame( engine.getServletContext().getAttribute( WikiSubsystems.SERVLET_CONTEXT_ATTRIBUTE ), controller.subsystems() );
            assertSame( engine.getAuditService(), controller.audit() );
            assertNotNull( controller.audit() );

            final List< Class< ? > > wired = List.of(
                WikiSubsystems.class,
                AuditService.class, com.wikantik.audit.AuditReadPolicy.class, com.wikantik.audit.AuditWiringHelper.Wired.class,
                com.wikantik.api.querylog.QueryLogService.class, com.wikantik.api.querylog.QueryLogReader.class,
                com.wikantik.api.briefing.BriefingLogService.class,
                com.wikantik.insights.runtime.ContentOpportunityService.class,
                com.wikantik.agentreports.AgentReportService.class,
                com.wikantik.seo.ContentDateWiringHelper.Wired.class,
                com.wikantik.citation.CitationWiringHelper.Wired.class,
                com.wikantik.featured.FeaturedWiringHelper.Wired.class );
            for ( final Class< ? > type : wired ) {
                assertNotNull( application.getBean( type ), type.getName() );
            }
            assertSame( engine.queryLogService(), application.getBean( com.wikantik.api.querylog.QueryLogService.class ) );
            assertSame( engine.queryLogReader(), application.getBean( com.wikantik.api.querylog.QueryLogReader.class ) );
            assertSame( engine.briefingLogService(), application.getBean( com.wikantik.api.briefing.BriefingLogService.class ) );
            assertSame( engine.contentOpportunityService(),
                application.getBean( com.wikantik.insights.runtime.ContentOpportunityService.class ) );
            assertSame( engine.agentReportService(), application.getBean( com.wikantik.agentreports.AgentReportService.class ) );
            assertSame( engine.getAuditReadPolicy(), application.getBean( com.wikantik.audit.AuditReadPolicy.class ) );
            assertTrue( servicesFoundByType( application ) > 45, "the managers and what the wiring made" );
        } finally {
            stop();
            started.clear();
            TestJNDIContext.reset();
        }
    }
}
