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
package com.wikantik.render;

import com.wikantik.TestEngine;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.ContextEnum;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.spi.Wiki;
import org.apache.commons.text.StringEscapeUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The generated reference pages, shown as a reader sees them. Their text comes from descriptions that mention wiki
 * syntax and HTML tags; one unescaped {@code <title>} hides the rest of the page, and <code>[{name}]</code> runs as a
 * plugin.
 */
class GeneratedReferencePagesRenderTest {

    private static final Pattern FENCE = Pattern.compile( "(?ms)^(`{3,}).*?^\\1$" );
    private static final Pattern HEADING = Pattern.compile( "(?m)^#{1,6} " );
    private static final Pattern TAG = Pattern.compile( "<[^>]+>" );
    private static final Pattern LINE_START = Pattern.compile( "^(#{1,6} |- |> |\\d+\\. )" );
    /** A code span, an escaped character, a link within the page, or emphasis. */
    private static final Pattern MARKUP = Pattern.compile( "`+([^`]+)`+|\\\\(\\p{Punct})|\\[([^\\[\\]]+)]\\(#[^)]*\\)|\\*" );
    private static final Pattern HTML_HEADING = Pattern.compile( "<h[1-6][ >]" );

    private final TestEngine engine = TestEngine.build();

    @AfterEach
    void tearDown() {
        engine.stop();
    }

    @ParameterizedTest
    @ValueSource( strings = { "WikantikHttpApiReference", "WikantikConfigurationReference" } )
    void every_section_is_shown_and_no_description_runs_as_wiki_syntax( final String name ) throws Exception {
        final String body = FrontmatterParser.parse( Files.readString( page( name ) ) ).body();
        final String html = render( name, body );

        assertEquals( HEADING.matcher( FENCE.matcher( body ).replaceAll( "" ) ).results().count(),
                HTML_HEADING.matcher( html ).results().count(), "headings shown on " + name );
        assertEquals( List.of(), notShown( body, html ), "lines of " + name + " that a reader does not see as written" );
        assertFalse( html.contains( "class=\"error\"" ), () -> around( html, "class=\"error\"" ) );
        assertFalse( html.contains( "class=\"createpage\"" ), () -> around( html, "class=\"createpage\"" ) );
    }

    @Test
    void an_unescaped_title_tag_is_what_the_first_check_catches() throws Exception {
        final String html = render( "Probe", "# One\n\nA '<title>' here.\n\n# Two\n" );

        assertTrue( html.contains( "One" ) );
        assertFalse( html.contains( "Two" ), "the renderer now survives this; the generators' escaping may be relaxed" );
    }

    /** The lines outside code blocks whose text is not in {@code html}. */
    private static List< String > notShown( final String body, final String html ) {
        // In code the wiki shows the backslash of an escaped table border, and adds "()" to a plugin call.
        final String shown = bare( StringEscapeUtils.unescapeHtml4( TAG.matcher( html ).replaceAll( "" ) )
                .replace( "\\|", "|" ).replace( "}]()", "}]" ) );
        return FENCE.matcher( body ).replaceAll( "" ).lines()
                .filter( line -> !line.startsWith( "|---" ) && !line.startsWith( "<!--" )
                        && !shown.contains( bare( text( line ) ) ) ).toList();
    }

    /** A line of the page's Markdown without its markup. */
    private static String text( final String line ) {
        return MARKUP.matcher( LINE_START.matcher( line ).replaceFirst( "" ) )
                .replaceAll( m -> Matcher.quoteReplacement( m.group( 1 ) != null ? m.group( 1 ).replace( "\\|", "|" )
                        : m.group( 2 ) != null ? m.group( 2 ) : m.group( 3 ) != null ? text( m.group( 3 ) ) : "" ) );
    }

    /** Without spaces and table borders. */
    private static String bare( final String text ) {
        return text.replaceAll( "[\\s|]+", "" );
    }

    private String render( final String name, final String body ) throws Exception {
        engine.saveText( name, "x" );
        final Context context = Wiki.context().create( engine, engine.getManager( PageManager.class ).getPage( name ) );
        context.setRequestContext( ContextEnum.PAGE_VIEW.getRequestContext() );
        return engine.getManager( RenderingManager.class ).textToHTML( context, body );
    }

    private static String around( final String html, final String what ) {
        final int at = html.indexOf( what );
        return html.substring( Math.max( 0, at - 200 ), Math.min( html.length(), at + 200 ) );
    }

    private static Path page( final String name ) {
        return Path.of( "../docs/wikantik-pages", name + ".md" );
    }
}
