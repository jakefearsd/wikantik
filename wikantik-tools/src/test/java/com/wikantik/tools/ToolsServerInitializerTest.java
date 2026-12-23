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
package com.wikantik.tools;

import com.wikantik.api.core.Engine;
import com.wikantik.api.spi.EngineSPI;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.ApiKeyServiceHolder;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterRegistration;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletRegistration;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.lang.reflect.Field;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tool-server counterpart to McpServerInitializerTest. Verifies the same wiring
 * contract — holder lookup uses engine properties, the resolved ApiKeyService is
 * passed to the filter constructor, and the filter is mounted at /tools/* —
 * since the recent IT regression that drove these tests affected both filters.
 */
class ToolsServerInitializerTest {

    private final FilterRegistration.Dynamic filterReg = mock( FilterRegistration.Dynamic.class );
    private final ServletRegistration.Dynamic servletReg = mock( ServletRegistration.Dynamic.class );

    private ServletContextEvent eventWith( final ServletContext ctx ) {
        final ServletContextEvent sce = mock( ServletContextEvent.class );
        when( sce.getServletContext() ).thenReturn( ctx );
        return sce;
    }

    private ServletContext servletContextWithRegistrations() {
        final ServletContext ctx = mock( ServletContext.class );
        when( ctx.addFilter( anyString(), any( Filter.class ) ) ).thenReturn( filterReg );
        when( ctx.addServlet( anyString(), any( jakarta.servlet.Servlet.class ) ) ).thenReturn( servletReg );
        return ctx;
    }

    private static ApiKeyService apiKeyServiceField( final Filter filter ) throws Exception {
        // The field lives on AbstractApiAccessFilter; walk up from the concrete class.
        for ( Class< ? > c = filter.getClass(); c != null; c = c.getSuperclass() ) {
            try {
                final Field f = c.getDeclaredField( "apiKeyService" );
                f.setAccessible( true );
                return ( ApiKeyService ) f.get( filter );
            } catch ( final NoSuchFieldException ignored ) {
                // keep walking up the hierarchy
            }
        }
        throw new NoSuchFieldException( "apiKeyService not found in hierarchy of " + filter.getClass() );
    }

    @Test
    void registersAccessFilterWithApiKeyServiceFromHolder() throws Exception {
        final ServletContext ctx = servletContextWithRegistrations();
        final ServletContextEvent sce = eventWith( ctx );

        final Properties engineProps = new Properties();
        engineProps.setProperty( "marker", "engine-props" );
        final Engine engine = mock( Engine.class );
        when( engine.getWikiProperties() ).thenReturn( engineProps );

        final EngineSPI engineSpi = mock( EngineSPI.class );
        when( engineSpi.find( ctx, null ) ).thenReturn( engine );

        final ApiKeyService injected = mock( ApiKeyService.class );

        try ( MockedStatic< Wiki > wikiStatic = mockStatic( Wiki.class );
              MockedStatic< ApiKeyServiceHolder > holderStatic = mockStatic( ApiKeyServiceHolder.class ) ) {
            wikiStatic.when( Wiki::engine ).thenReturn( engineSpi );
            holderStatic.when( () -> ApiKeyServiceHolder.get( engineProps ) ).thenReturn( injected );

            new ToolsServerInitializer().contextInitialized( sce );

            holderStatic.verify( () -> ApiKeyServiceHolder.get( engineProps ), times( 1 ) );

            final ArgumentCaptor< Filter > filterCaptor = ArgumentCaptor.forClass( Filter.class );
            verify( ctx ).addFilter( eq( "ToolsAccessFilter" ), filterCaptor.capture() );
            final Filter filter = filterCaptor.getValue();
            assertNotNull( filter, "Initializer must construct and register a filter instance" );
            assertSame( injected, apiKeyServiceField( filter ),
                    "Filter must hold the exact ApiKeyService returned by the holder" );
        }
    }

    @Test
    void registersFilterAtToolsUrlPattern() {
        final ServletContext ctx = servletContextWithRegistrations();
        final ServletContextEvent sce = eventWith( ctx );

        final Engine engine = mock( Engine.class );
        when( engine.getWikiProperties() ).thenReturn( new Properties() );

        final EngineSPI engineSpi = mock( EngineSPI.class );
        when( engineSpi.find( ctx, null ) ).thenReturn( engine );

        try ( MockedStatic< Wiki > wikiStatic = mockStatic( Wiki.class );
              MockedStatic< ApiKeyServiceHolder > holderStatic = mockStatic( ApiKeyServiceHolder.class ) ) {
            wikiStatic.when( Wiki::engine ).thenReturn( engineSpi );
            holderStatic.when( () -> ApiKeyServiceHolder.get( any( Properties.class ) ) ).thenReturn( null );

            new ToolsServerInitializer().contextInitialized( sce );

            final ArgumentCaptor< String > patterns = ArgumentCaptor.forClass( String.class );
            verify( filterReg ).addMappingForUrlPatterns( any(), eq( true ), patterns.capture() );
            assertEquals( "/tools/*", patterns.getValue(),
                    "Tools filter must guard the /tools/* path tree exactly" );
            // isMatchAfter=true: the WikiFilters filters (HaRoleFilter) run first, so a standby answers 503 before any key lookup.
        }
    }

    @Test
    void engineLookupFailureStillRegistersFilterButWithoutDbKeys() throws Exception {
        // Tool server differs from MCP: when the engine is unavailable, the
        // initializer logs a warning and proceeds with engine == null so the
        // OpenAPI placeholder still serves. The filter must be registered with
        // a null ApiKeyService — never silently skipped — otherwise an
        // unprotected /tools/* path could appear without operator knowledge.
        final ServletContext ctx = servletContextWithRegistrations();
        final ServletContextEvent sce = eventWith( ctx );

        final EngineSPI engineSpi = mock( EngineSPI.class );
        when( engineSpi.find( ctx, null ) ).thenThrow( new RuntimeException( "boom" ) );

        try ( MockedStatic< Wiki > wikiStatic = mockStatic( Wiki.class );
              MockedStatic< ApiKeyServiceHolder > holderStatic = mockStatic( ApiKeyServiceHolder.class ) ) {
            wikiStatic.when( Wiki::engine ).thenReturn( engineSpi );

            new ToolsServerInitializer().contextInitialized( sce );

            // Holder must not be queried when no engine — the conditional in the
            // initializer guards against the NPE that would otherwise happen.
            holderStatic.verifyNoInteractions();

            final ArgumentCaptor< Filter > filterCaptor = ArgumentCaptor.forClass( Filter.class );
            verify( ctx ).addFilter( eq( "ToolsAccessFilter" ), filterCaptor.capture() );
            assertNull( apiKeyServiceField( filterCaptor.getValue() ),
                    "Filter must be installed with null ApiKeyService when engine is missing" );
        }
    }

    // ---- mutation-driven additions ----

    private Engine engineReturningProps( final ServletContext ctx ) {
        final Engine engine = mock( Engine.class );
        when( engine.getWikiProperties() ).thenReturn( new Properties() );
        final EngineSPI engineSpi = mock( EngineSPI.class );
        when( engineSpi.find( ctx, null ) ).thenReturn( engine );
        enginesSpi = engineSpi;
        return engine;
    }

    private EngineSPI enginesSpi;

    @Test
    void servletIsMountedAtToolsPatternStartedEarlyAndBothRegistrationsAreAsyncCapable() {
        final ServletContext ctx = servletContextWithRegistrations();
        engineReturningProps( ctx );
        try ( MockedStatic< Wiki > wikiStatic = mockStatic( Wiki.class );
              MockedStatic< ApiKeyServiceHolder > holderStatic = mockStatic( ApiKeyServiceHolder.class ) ) {
            wikiStatic.when( Wiki::engine ).thenReturn( enginesSpi );
            holderStatic.when( () -> ApiKeyServiceHolder.get( any( Properties.class ) ) ).thenReturn( null );

            new ToolsServerInitializer().contextInitialized( eventWith( ctx ) );

            verify( ctx ).addServlet( eq( "ToolsOpenApiServlet" ), any( jakarta.servlet.Servlet.class ) );
            verify( servletReg ).addMapping( "/tools/*" );
            verify( servletReg ).setLoadOnStartup( 2 );
            verify( servletReg ).setAsyncSupported( true );
            verify( filterReg ).setAsyncSupported( true );
            verify( filterReg ).addMappingForUrlPatterns(
                    eq( java.util.EnumSet.of( jakarta.servlet.DispatcherType.REQUEST ) ), eq( true ), eq( "/tools/*" ) );
        }
    }

    @Test
    void toolMetricsAreRegisteredWithTheSharedMeterRegistry() {
        final ServletContext ctx = servletContextWithRegistrations();
        engineReturningProps( ctx );
        try ( MockedStatic< Wiki > wikiStatic = mockStatic( Wiki.class );
              MockedStatic< ApiKeyServiceHolder > holderStatic = mockStatic( ApiKeyServiceHolder.class );
              MockedStatic< ToolsMetricsBridge > bridge = mockStatic( ToolsMetricsBridge.class ) ) {
            wikiStatic.when( Wiki::engine ).thenReturn( enginesSpi );
            holderStatic.when( () -> ApiKeyServiceHolder.get( any( Properties.class ) ) ).thenReturn( null );

            new ToolsServerInitializer().contextInitialized( eventWith( ctx ) );

            bridge.verify( () -> ToolsMetricsBridge.register( any(), any( ToolsMetrics.class ) ), times( 1 ) );
        }
    }

    @Test
    void toolCountIsPublishedOnlyWhenAnEngineAndAtLeastOneToolExist() {
        final Engine engine = mock( Engine.class );
        final ToolsConfig config = new ToolsConfig( new Properties() );
        final String valueName = "tools" + '.' + "openapi";
        try ( MockedStatic< com.wikantik.livevalues.ToolCountLiveValue > live =
                      mockStatic( com.wikantik.livevalues.ToolCountLiveValue.class ) ) {
            ToolsServerInitializer.publishToolCount( engine, new ToolsOpenApiServlet() );
            ToolsServerInitializer.publishToolCount( null, new ToolsOpenApiServlet( engine, config, null ) );
            live.verifyNoInteractions();

            ToolsServerInitializer.publishToolCount( engine, new ToolsOpenApiServlet( engine, config, null ) );
            live.verify( () -> com.wikantik.livevalues.ToolCountLiveValue.register( engine, valueName, 2 ), times( 1 ) );
        }
    }
}
