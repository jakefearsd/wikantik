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
import com.wikantik.api.engine.Initializable;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.ReferenceManager;
import com.wikantik.api.managers.SystemPageRegistry;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.AuthorizationManager;
import com.wikantik.auth.UserManager;
import com.wikantik.auth.acl.AclManager;
import com.wikantik.auth.authorize.GroupManager;
import com.wikantik.cache.CachingManager;
import com.wikantik.content.PageRenamer;
import com.wikantik.content.RecentArticlesManager;
import com.wikantik.diff.DifferenceManager;
import com.wikantik.filters.FilterManager;
import com.wikantik.i18n.InternationalizationManager;
import com.wikantik.plugin.PluginManager;
import com.wikantik.render.RenderingManager;
import com.wikantik.search.SearchManager;
import com.wikantik.testing.LogCapture;
import com.wikantik.ui.CommandResolver;
import com.wikantik.ui.DefaultCommandResolver;
import com.wikantik.ui.progress.ProgressManager;
import com.wikantik.url.URLConstructor;
import com.wikantik.util.ClassUtil;
import com.wikantik.variables.VariableManager;
import jakarta.servlet.ServletContext;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Pins how the engine creates its class-mapped managers: one after another in a fixed order on the start-up thread,
 * each visible to {@code getManager} only once its constructor has returned and already during its own
 * {@code initialize}, and what is logged and thrown when one of them cannot be created. Written against the plain map
 * the engine kept its services in before they became Spring beans; the framework must not change any of it.
 */
class ManagerCreationTest {

    /** Every manager type in creation order. */
    private static final List< Class< ? > > ORDER = List.of(
        CommandResolver.class, URLConstructor.class, CachingManager.class,
        PageManager.class, AttachmentManager.class,
        PluginManager.class, DifferenceManager.class, VariableManager.class, SearchManager.class,
        AuthenticationManager.class, AuthorizationManager.class, UserManager.class, GroupManager.class,
        ProgressManager.class, AclManager.class, InternationalizationManager.class, FilterManager.class,
        PageRenamer.class, RenderingManager.class, SystemPageRegistry.class, RecentArticlesManager.class,
        ReferenceManager.class );

    /** One construction: the implementation, its constructor arguments, the thread, and what could be looked up then. */
    private record Construction( String implementation, List< String > arguments, Thread thread, List< Class< ? > > visible ) {
    }

    private static Properties isolatedProps( final String label ) {
        final Properties props = TestEngine.getTestProperties();
        final String suffix = "managers-" + label + "-" + System.nanoTime();
        props.setProperty( "wikantik.fileSystemProvider.pageDir", "target/" + suffix + "/pages" );
        props.setProperty( "wikantik.basicAttachmentProvider.storageDir", "target/" + suffix + "/attachments" );
        props.setProperty( "wikantik.workDir", "target/" + suffix + "/work" );
        props.put( AuthenticationManager.PROP_LOGIN_THROTTLING, "false" );
        return props;
    }

    /** The manager types {@code getManager} answers for now, in creation order. */
    private static List< Class< ? > > visibleIn( final ServletContext context ) {
        final WikiEngine engine = ( WikiEngine ) context.getAttribute( WikiEngineInstances.ATTR_WIKIENGINE );
        return ORDER.stream().< Class< ? > >filter( type -> engine.getManager( type ) != null ).toList();
    }

    private static String describe( final Object argument ) {
        return argument instanceof Engine ? "engine" : argument instanceof Properties ? "properties" : argument.toString();
    }

    @Test
    void managersAreConstructedOneByOneInOrderAndUnknownUntilThen() {
        final ServletContext context = HttpMockFactory.createServletContext( "managers-order" );
        final List< Construction > constructions = new ArrayList<>();
        try ( MockedStatic< ClassUtil > mapped = Mockito.mockStatic( ClassUtil.class, call -> {
            if ( "getMappedObject".equals( call.getMethod().getName() ) && call.getMethod().getParameterCount() == 2 ) {
                final Object[] all = call.getArguments();
                constructions.add( new Construction( ( String ) all[ 0 ],
                    Arrays.stream( all, 1, all.length ).map( ManagerCreationTest::describe ).toList(),
                    Thread.currentThread(), visibleIn( context ) ) );
            }
            return call.callRealMethod();
        } ) ) {
            final WikiEngine engine = WikiEngine.getInstance( context, isolatedProps( "order" ) );
            engine.stop();
        }

        final List< String > implementations = List.of(
            "com.wikantik.ui.CommandResolver [engine, properties]",
            "com.wikantik.url.ShortViewURLConstructor []",
            "com.wikantik.cache.CachingManager [engine, properties]",
            "com.wikantik.api.managers.PageManager [engine, properties]",
            "com.wikantik.api.managers.AttachmentManager [engine, properties]",
            "com.wikantik.plugin.PluginManager [engine, properties]",
            "com.wikantik.diff.DifferenceManager [engine, properties]",
            "com.wikantik.variables.VariableManager [properties]",
            "com.wikantik.search.SearchManager [engine, properties]",
            "com.wikantik.auth.AuthenticationManager []",
            "com.wikantik.auth.AuthorizationManager []",
            "com.wikantik.auth.UserManager []",
            "com.wikantik.auth.authorize.GroupManager []",
            "com.wikantik.ui.progress.ProgressManager [engine]",
            "com.wikantik.auth.acl.DefaultAclManager []",
            "com.wikantik.i18n.InternationalizationManager [engine]",
            "com.wikantik.filters.FilterManager [engine, properties]",
            "com.wikantik.content.PageRenamer [engine, properties]",
            "com.wikantik.render.RenderingManager []",
            "com.wikantik.api.managers.SystemPageRegistry []",
            "com.wikantik.content.RecentArticlesManager []",
            "com.wikantik.pagegraph.references.DefaultReferenceManager [engine]" );
        assertEquals( implementations, constructions.stream().map( c -> c.implementation() + " " + c.arguments() ).toList() );
        for ( int i = 0; i < constructions.size(); i++ ) {
            assertEquals( ORDER.subList( 0, i ), constructions.get( i ).visible(),
                "what can be looked up while " + constructions.get( i ).implementation() + " is constructed" );
        }
        assertEquals( List.of( Thread.currentThread() ), constructions.stream().map( Construction::thread ).distinct().toList() );
    }

    /** Asks for itself and for a later manager, from its constructor and from {@code initialize}. */
    public static class CuriousCommandResolver extends DefaultCommandResolver implements Initializable {

        static final List< String > SEEN = Collections.synchronizedList( new ArrayList<>() );

        public CuriousCommandResolver( final Engine engine, final Properties properties ) {
            super( engine, properties );
            look( engine, "constructor" );
        }

        @Override
        public void initialize( final Engine engine, final Properties props ) {
            look( engine, "initialize" );
        }

        private void look( final Engine engine, final String phase ) {
            final CommandResolver self = ( ( WikiEngine ) engine ).getManager( CommandResolver.class );
            SEEN.add( phase + ": itself " + ( self == this ) + ", nothing " + ( self == null )
                + ", page manager " + ( ( WikiEngine ) engine ).getManager( PageManager.class ) );
        }
    }

    /** What the class mapping would do if it named {@code implementation} for {@code type}. */
    private static MockedStatic< ClassUtil > mapping( final Class< ? > type, final String implementation ) {
        return Mockito.mockStatic( ClassUtil.class, call ->
            "getMappedObject".equals( call.getMethod().getName() ) && call.getMethod().getParameterCount() == 2
                    && type.getName().equals( call.getArgument( 0 ) )
                ? ClassUtil.buildInstance( Class.forName( implementation ),
                    Arrays.copyOfRange( call.getArguments(), 1, call.getArguments().length ) )
                : call.callRealMethod() );
    }

    @Test
    void aManagerFindsItselfDuringInitializeButNotInItsConstructor() {
        CuriousCommandResolver.SEEN.clear();
        final ServletContext context = HttpMockFactory.createServletContext( "managers-self" );
        try ( MockedStatic< ClassUtil > mapped = mapping( CommandResolver.class, CuriousCommandResolver.class.getName() ) ) {
            final WikiEngine engine = WikiEngine.getInstance( context, isolatedProps( "self" ) );
            assertInstanceOf( CuriousCommandResolver.class, engine.getManager( CommandResolver.class ) );
            engine.stop();
        }
        assertEquals( List.of( "constructor: itself false, nothing true, page manager null",
            "initialize: itself true, nothing false, page manager null" ), CuriousCommandResolver.SEEN );
    }

    static Stream< Arguments > failures() {
        final String unknown = "JSPWiki could not start, due to an unknown exception when starting.";
        return Stream.of(
            Arguments.of( new IllegalStateException( "boom" ), "Failed to start managers.", "Failed to start managers: boom" ),
            Arguments.of( new ClassNotFoundException( "boom" ),
                "JSPWiki could not start, URLConstructor was not found: boom", "boom" ),
            Arguments.of( new InstantiationException( "boom" ),
                "JSPWiki could not start, URLConstructor could not be instantiated: boom", "boom" ),
            Arguments.of( new IllegalAccessException( "boom" ),
                "JSPWiki could not start, URLConstructor cannot be accessed: boom", "boom" ),
            Arguments.of( new InvocationTargetException( new IllegalStateException( "inner" ), "boom" ), unknown,
                "Failed to start. Caused by: boom; please check log files for better information." ),
            Arguments.of( new NoSuchMethodException( "boom" ), unknown,
                "Failed to start. Caused by: boom; please check log files for better information." ),
            Arguments.of( new WikiException( "boom" ), unknown,
                "Failed to start. Caused by: boom; please check log files for better information." ) );
    }

    @ParameterizedTest
    @MethodSource( "failures" )
    void aManagerThatCannotBeConstructedIsReportedByExceptionType( final Exception failure, final String logged,
            final String message ) throws Exception {
        final ServletContext context = HttpMockFactory.createServletContext( "managers-failure" );
        final WikiEngine engine = new WikiEngine( context, "managers-failure" );
        try ( LogCapture log = new LogCapture( WikiEngine.class, Level.FATAL );
              MockedStatic< ClassUtil > mapped = failing( DifferenceManager.class, failure ) ) {
            final WikiException thrown = assertThrows( WikiException.class, () -> engine.initialize( isolatedProps( "failure" ) ) );
            assertEquals( message, thrown.getMessage() );
            assertSame( failure, thrown.getCause() );
            final List< LogEvent > fatal = log.events();
            assertEquals( List.of( logged ), fatal.stream().map( e -> e.getMessage().getFormattedMessage() ).toList() );
            assertSame( failure, fatal.getFirst().getThrown() );
        }
        assertEquals( ORDER.subList( 0, ORDER.indexOf( DifferenceManager.class ) ), visibleIn( context ),
            "the managers before the failure stay, the failed one and the later ones do not exist" );
        assertNull( engine.getManager( DifferenceManager.class ), "asking again does not try again" );
    }

    @Test
    void anErrorInAConstructorPassesThroughUntouched() throws Exception {
        final ServletContext context = HttpMockFactory.createServletContext( "managers-error" );
        final WikiEngine engine = new WikiEngine( context, "managers-error" );
        final NoClassDefFoundError failure = new NoClassDefFoundError( "gone" );
        try ( LogCapture log = new LogCapture( WikiEngine.class, Level.FATAL );
              MockedStatic< ClassUtil > mapped = failing( DifferenceManager.class, failure ) ) {
            assertSame( failure, assertThrows( NoClassDefFoundError.class, () -> engine.initialize( isolatedProps( "error" ) ) ) );
            assertEquals( List.of(), log.events() );
        }
    }

    @Test
    void aReferenceManagerThatCannotBeConstructedIsWrappedFirst() throws Exception {
        final WikiEngine engine = new WikiEngine( HttpMockFactory.createServletContext( "managers-ref" ), "managers-ref" );
        final IllegalStateException failure = new IllegalStateException( "boom" );
        try ( LogCapture log = new LogCapture( WikiEngine.class, Level.FATAL );
              MockedStatic< ClassUtil > mapped = failing( "com.wikantik.pagegraph.references.DefaultReferenceManager", failure ) ) {
            final WikiException thrown = assertThrows( WikiException.class, () -> engine.initialize( isolatedProps( "ref" ) ) );
            assertEquals( "Failed to start. Caused by: Could not instantiate ReferenceManager: boom; "
                + "please check log files for better information.", thrown.getMessage() );
            assertEquals( "Could not instantiate ReferenceManager: boom", thrown.getCause().getMessage() );
            assertSame( failure, thrown.getCause().getCause() );
        }
    }

    private static MockedStatic< ClassUtil > failing( final Class< ? > type, final Throwable failure ) {
        return failing( type.getName(), failure );
    }

    private static MockedStatic< ClassUtil > failing( final String requested, final Throwable failure ) {
        return Mockito.mockStatic( ClassUtil.class, call -> {
            if ( "getMappedObject".equals( call.getMethod().getName() ) && requested.equals( call.getArgument( 0 ) ) ) {
                throw failure;
            }
            return call.callRealMethod();
        } );
    }
}
