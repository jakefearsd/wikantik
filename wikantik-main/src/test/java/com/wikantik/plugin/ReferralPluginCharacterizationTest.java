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
import com.wikantik.api.core.Context;
import com.wikantik.api.exceptions.PluginException;
import com.wikantik.api.spi.Wiki;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.wikantik.TestEngine.with;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Characterization of the {@link AbstractReferralPlugin} options (include/exclude, sorting, separators, counting,
 * truncation), driven through {@link ReferringPagesPlugin}; pinned before the class is decomposed.
 */
class ReferralPluginCharacterizationTest {

    static final TestEngine engine = TestEngine.build(
            with( "wikantik.cache.enable", "false" ),
            with( "wikantik.breakTitleWithSpaces", "false" ) );
    static final PluginManager manager = engine.getManager( PluginManager.class );

    private final List< String > created = new ArrayList<>();
    private Context context;

    @BeforeEach
    void setUp() throws Exception {
        save( "RcTarget", "Target." );
        save( "RcBravo", "Links to [RcTarget]()." );
        save( "RcAlpha", "Links to [RcTarget]()." );
        save( "RcSkipMe", "Links to [RcTarget]()." );
        context = Wiki.context().create( engine, HttpMockFactory.createHttpRequest(), Wiki.contents().page( engine, "RcTarget" ) );
    }

    @AfterEach
    void tearDown() {
        created.forEach( engine::deleteTestPage );
        created.clear();
        TestEngine.emptyWorkDir();
    }

    private void save( final String name, final String text ) throws Exception {
        engine.saveText( name, text );
        created.add( name );
    }

    private String run( final String args ) throws Exception {
        return manager.execute( context, "{ReferringPagesPlugin " + args + "}" );
    }

    @Test
    void countShowsNumberOfReferrers() throws Exception {
        assertTrue( run( "show=count" ).contains( "3" ) );
    }

    @Test
    void excludeBeatsIncludeAndGlobWildcardsApply() throws Exception {
        final String out = run( "include='Rc*' exclude='*Skip*'" );
        assertTrue( out.contains( "RcBravo" ), out );
        assertTrue( out.contains( "RcAlpha" ), out );
        assertFalse( out.contains( "RcSkipMe" ), out );
    }

    @Test
    void questionMarkMatchesExactlyOneCharacter() throws Exception {
        final String out = run( "include='RcAlph?'" );
        assertTrue( out.contains( "RcAlpha" ), out );
        assertFalse( out.contains( "RcBravo" ), out );
    }

    @Test
    void commaSeparatedIncludeListsAreAlternatives() throws Exception {
        final String out = run( "include='RcAlpha,RcBravo'" );
        assertTrue( out.contains( "RcAlpha" ) && out.contains( "RcBravo" ), out );
        assertFalse( out.contains( "RcSkipMe" ), out );
    }

    @Test
    void everySortOrderListsAlphabetically() throws Exception {
        for ( final String args : new String[]{ "", "sortOrder=java", "sortOrder=human", "sortOrder=locale" } ) {
            final String out = run( args );
            assertTrue( out.indexOf( "RcAlpha" ) < out.indexOf( "RcBravo" ), args + ": " + out );
        }
    }

    @Test
    void customSeparatorAppearsBetweenItems() throws Exception {
        final String out = run( "include='RcAlpha,RcBravo' separator=' ~~ ' before='' after=''" );
        assertTrue( out.contains( "RcAlpha" ) && out.contains( "RcBravo" ), out );
        assertTrue( out.contains( "~~" ), out );
    }

    @Test
    void lastModifiedWithoutCountIsRejected() {
        final PluginException e = assertThrows( PluginException.class, () -> run( "showLastModified=true" ) );
        assertTrue( e.getMessage().contains( "showLastModified=true is only valid if show=count" ), e.getMessage() );
    }

    @Test
    void countWithLastModifiedAppendsADate() throws Exception {
        final String out = run( "show=count showLastModified=true" );
        assertTrue( out.matches( "(?s).*3 \\(.+\\).*" ), out );
    }

    @Test
    void maxwidthDoesNotTruncateMarkdownLinks() throws Exception {
        // The cut transmutator only reaches wiki-syntax links; Markdown link text is left whole.
        final String out = run( "include='RcAlpha' maxwidth=4" );
        assertTrue( out.contains( ">RcAlpha</a>" ), out );
    }

    @Test
    void columnsWrapTheList() throws Exception {
        final String out = run( "columns=3" );
        assertTrue( out.contains( "columns:3;" ), out );
    }
}
