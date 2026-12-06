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
package com.wikantik.plugin;

import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.WikiSession;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Session;
import com.wikantik.api.exceptions.PluginException;
import com.wikantik.api.plugin.Plugin;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.AuthenticationManager;
import com.wikantik.auth.Users;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Characterization of {@link DefaultPluginManager}: the plugin argument grammar, the error rendering and the
 * failure paths of {@code execute}, pinned before the class is decomposed.
 */
class DefaultPluginManagerCharacterizationTest {

    static final TestEngine engine = TestEngine.build();
    static final DefaultPluginManager manager = ( DefaultPluginManager ) engine.getManager( PluginManager.class );

    /** Throws an unchecked exception, exercising the catch-all in execute(). */
    public static class RuntimeFailingPlugin implements Plugin {
        @Override
        public String execute( final Context context, final Map< String, String > params ) {
            throw new IllegalStateException( "boom-runtime" );
        }
    }

    /** Throws a PluginException with a recognisable message. */
    public static class PluginFailingPlugin implements Plugin {
        @Override
        public String execute( final Context context, final Map< String, String > params ) throws PluginException {
            throw new PluginException( "boom-plugin" );
        }
    }

    private Context guest() {
        return Wiki.context().create( engine, Wiki.contents().page( engine, "Testpage" ) );
    }

    private Context admin() throws Exception {
        final HttpServletRequest request = HttpMockFactory.createHttpRequest();
        final Session session = WikiSession.getWikiSession( engine, request );
        engine.getManager( AuthenticationManager.class ).login( session, request, Users.ADMIN, Users.ADMIN_PASS );
        return Wiki.context().create( engine, request, Wiki.contents().page( engine, "Testpage" ) );
    }

    // ============== argument grammar ==============

    @Test
    void nullArgumentStringYieldsEmptyMap() throws Exception {
        assertTrue( DefaultPluginManager.parseArgString( null ).isEmpty() );
    }

    @Test
    void emptyArgumentStringYieldsOnlyCmdline() throws Exception {
        final Map< String, String > m = DefaultPluginManager.parseArgString( "" );
        assertEquals( Map.of( PluginManager.PARAM_CMDLINE, "" ), m );
    }

    @Test
    void alternatingWordsAreParameterAndValue() throws Exception {
        final Map< String, String > m = DefaultPluginManager.parseArgString( "a=b c=d" );
        assertEquals( "a=b c=d", m.get( PluginManager.PARAM_CMDLINE ) );
        assertEquals( "b", m.get( "a" ) );
        assertEquals( "d", m.get( "c" ) );
    }

    @Test
    void singleQuotesGroupWordsAndKeepSpaces() throws Exception {
        final Map< String, String > m = DefaultPluginManager.parseArgString( "text='hello big world' tag=b" );
        assertEquals( "hello big world", m.get( "text" ) );
        assertEquals( "b", m.get( "tag" ) );
    }

    @Test
    void numbersAreRenderedAsIntegers() throws Exception {
        final Map< String, String > m = DefaultPluginManager.parseArgString( "count=42 ratio=7.9" );
        assertEquals( "42", m.get( "count" ) );
        assertEquals( "7", m.get( "ratio" ) );
    }

    @Test
    void danglingParameterWithoutValueIsDropped() throws Exception {
        final Map< String, String > m = DefaultPluginManager.parseArgString( "a=b lonely" );
        assertEquals( "b", m.get( "a" ) );
        assertFalse( m.containsKey( "lonely" ) );
    }

    @Test
    void blankLineStartsBodyAndEndsParameters() throws Exception {
        final Map< String, String > m = DefaultPluginManager.parseArgString( "a=b\n\nline one\nline two" );
        assertEquals( "b", m.get( "a" ) );
        assertEquals( "line one\nline two", m.get( PluginManager.PARAM_BODY ) );
    }

    @Test
    void singleNewlineDoesNotStartBody() throws Exception {
        final Map< String, String > m = DefaultPluginManager.parseArgString( "a=b\nc=d" );
        assertEquals( "b", m.get( "a" ) );
        assertEquals( "d", m.get( "c" ) );
        assertFalse( m.containsKey( PluginManager.PARAM_BODY ) );
    }

    @Test
    void instanceParseArgsDelegatesToTheStaticParser() throws Exception {
        assertEquals( DefaultPluginManager.parseArgString( "x='y z' n=3" ), manager.parseArgs( "x='y z' n=3" ) );
    }

    // ============== execute: failure paths and error rendering ==============

    @Test
    void runtimeFailureIsWrappedWithoutDebug() {
        final PluginException e = assertThrows( PluginException.class,
                () -> manager.execute( guest(), RuntimeFailingPlugin.class.getName(), new HashMap<>() ) );
        assertNotNull( e.getCause() );
        assertInstanceOf( IllegalStateException.class, e.getCause() );
    }

    @Test
    void runtimeFailureIsNotRenderedForNonAdminEvenWithDebug() {
        final Map< String, String > params = new HashMap<>( Map.of( PluginManager.PARAM_DEBUG, "true" ) );
        assertThrows( PluginException.class,
                () -> manager.execute( guest(), RuntimeFailingPlugin.class.getName(), params ) );
    }

    @Test
    void runtimeFailureRendersStackTraceAndParametersForAdminWithDebug() throws Exception {
        final Map< String, String > params = new HashMap<>();
        params.put( PluginManager.PARAM_DEBUG, "true" );
        params.put( "alpha", "beta" );
        final String html = manager.execute( admin(), RuntimeFailingPlugin.class.getName(), params );
        assertTrue( html.contains( "class=\"debug\"" ), html );
        assertTrue( html.contains( "Plugin execution failed, stack trace follows:" ), html );
        assertTrue( html.contains( "boom-runtime" ), html );
        assertTrue( html.contains( "Parameters to the plugin" ), html );
        assertTrue( html.contains( "alpha'='beta" ), html );
    }

    @Test
    void pluginExceptionRendersForAdminWithDebugAndRethrowsOtherwise() throws Exception {
        final Map< String, String > params = new HashMap<>( Map.of( PluginManager.PARAM_DEBUG, "true" ) );
        final String html = manager.execute( admin(), PluginFailingPlugin.class.getName(), params );
        assertTrue( html.contains( "boom-plugin" ), html );
        final PluginException e = assertThrows( PluginException.class,
                () -> manager.execute( guest(), PluginFailingPlugin.class.getName(), new HashMap<>() ) );
        assertEquals( "boom-plugin", e.getMessage() );
    }

    @Test
    void commandlineWithOrWithoutTrailingBraceExecutes() throws Exception {
        assertEquals( "hi", manager.execute( guest(), "{SamplePlugin text=hi}" ) );
        assertEquals( "hi", manager.execute( guest(), "{SamplePlugin text=hi" ) );
    }

    @Test
    void commandlineNamingAMissingPluginFailsWithPluginException() {
        assertThrows( PluginException.class, () -> manager.execute( guest(), "{NoSuchPluginAnywhere9 a=b}" ) );
    }

    // ============== module info include text ==============

    @Test
    void includeTextOfARegisteredModuleWithAMissingResourceDegradesGracefully() {
        final DefaultPluginManager.WikiPluginInfo info = manager.getModuleInfo( "samplealias" );
        assertNotNull( info );
        assertDoesNotThrow( () -> info.getIncludeText( "script" ) );
        assertEquals( "", info.getIncludeText( "script" ) );
        assertDoesNotThrow( () -> info.getIncludeText( "stylesheet" ) );
        assertEquals( "", info.getIncludeText( "stylesheet" ) );
    }

    @Test
    void registeredModulesAreReachableByNameAliasAndClassName() {
        final DefaultPluginManager.WikiPluginInfo byAlias = manager.getModuleInfo( "samplealias" );
        assertNotNull( byAlias );
        assertSame( byAlias, manager.getModuleInfo( "SamplePlugin" ) );
        assertSame( byAlias, manager.getModuleInfo( SamplePlugin.class.getName() ) );
        assertEquals( "samplealias", byAlias.getAlias() );
    }
}
