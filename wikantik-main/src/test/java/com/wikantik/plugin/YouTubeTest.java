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

import com.wikantik.TestEngine;
import com.wikantik.api.core.Context;
import com.wikantik.api.exceptions.PluginException;
import com.wikantik.render.RenderingManager;
import com.wikantik.api.spi.Wiki;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.wikantik.TestEngine.with;
import static org.junit.jupiter.api.Assertions.*;

class YouTubeTest {

    static TestEngine testEngine = TestEngine.build( with( "wikantik.cache.enable", "false" ) );
    static PluginManager manager = testEngine.getManager( PluginManager.class );

    Context context;

    @BeforeEach
    void setUp() throws Exception {
        testEngine.saveText( "YouTubeTestPage", "YouTube plugin test page" );
        context = Wiki.context().create( testEngine, Wiki.contents().page( testEngine, "YouTubeTestPage" ) );
    }

    @AfterEach
    void tearDown() {
        testEngine.deleteTestPage( "YouTubeTestPage" );
        TestEngine.emptyWorkDir();
    }

    @Test
    void writesFigureLinkImageAndCaption() throws Exception {
        final String res = manager.execute( context,
                "{INSERT com.wikantik.plugin.YouTube id='dQw4w9WgXcQ' title='Intro' start='90'}" );
        final String href = "https://www.youtube.com/watch?v=dQw4w9WgXcQ&amp;t=90s";
        assertTrue( res.contains( "<figure class=\"wk-youtube\">" ), res );
        assertTrue( res.contains( "<a class=\"wk-youtube-link\" href=\"" + href + "\" title=\"Intro\">" ), res );
        assertTrue( res.contains( "<img src=\"https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg\" alt=\"Intro\" width=\"480\" height=\"360\">" ), res );
        assertTrue( res.contains( "<figcaption><a href=\"" + href + "\">Intro</a> (YouTube)</figcaption>" ), res );
    }

    @Test
    void titleIsOnlyEverEscaped() throws Exception {
        final String nasty = "a\"b<c>&'d";
        final String out = new YouTube().execute( context, java.util.Map.of( "id", "dQw4w9WgXcQ", "title", nasty ) );
        assertFalse( out.contains( "a\"b" ), out );
        assertFalse( out.contains( "<c>" ), out );
        assertFalse( out.contains( "'d" ), out );
        assertFalse( out.contains( "b<c" ), out );
        assertTrue( out.contains( "title=\"a&quot;b&lt;c&gt;&amp;&#39;d\"" ), out );
    }

    @Test
    void missingTitleThrowsPluginException() {
        assertThrows( PluginException.class, () ->
                manager.execute( context, "{INSERT com.wikantik.plugin.YouTube id='dQw4w9WgXcQ'}" ) );
    }

    @Test
    // the sanitizer writes = in attribute values as &#61;, which a browser decodes back
    void wholePageRenderSurvivesTheSanitizer() throws Exception {
        testEngine.saveText( "YouTubeTestPage", "Before\n\n[{YouTube id='dQw4w9WgXcQ' title='Intro'}]()\n\nAfter" );
        final String html = testEngine.getManager( RenderingManager.class ).getHTML( "YouTubeTestPage" );
        assertTrue( html.contains( "<figure class=\"wk-youtube\">" ), html );
        assertTrue( html.contains( "class=\"wk-youtube-link\"" ), html );
        assertTrue( html.contains( "href=\"https://www.youtube.com/watch?v&#61;dQw4w9WgXcQ\"" ), html );
        assertTrue( html.contains( "src=\"https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg\"" ), html );
        assertTrue( html.contains( "<figcaption><a href=\"https://www.youtube.com/watch?v&#61;dQw4w9WgXcQ\">Intro</a>" ), html );
    }

    @Test
    // exactly what the editor form writes for brackets, quotes and a }] inside the title
    void formEscapedTitlesRenderAndParseToTheSameText() throws Exception {
        final String[][] cases = {
                { "title='a}\\]b'", "a}]b" },
                { "title='it\\'s \\[v2\\]'", "it&#39;s [v2]" },
        };
        final String[] plain = { "a}]b", "it's [v2]" };
        for( int i = 0; i < cases.length; i++ ) {
            final String call = "[{YouTube id='dQw4w9WgXcQ' " + cases[ i ][ 0 ] + "}]()";
            testEngine.saveText( "YouTubeTestPage", "Before\n\n" + call + "\n\nAfter" );
            final String html = testEngine.getManager( RenderingManager.class ).getHTML( "YouTubeTestPage" );
            final String shown = cases[ i ][ 1 ];
            assertTrue( html.contains( "title=\"" + shown + "\"" ), html );
            assertTrue( html.contains( "alt=\"" + shown + "\"" ), html );
            assertTrue( html.contains( ">" + shown + "</a> (YouTube)" ), html );
            assertFalse( html.contains( "()" ), html );
            assertEquals( plain[ i ], YouTubeCalls.find( "Before\n\n" + call + "\n\nAfter" ).get( 0 ).title() );
        }
    }
}
