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
package com.wikantik.auth.acl;

import com.wikantik.testing.Fuzz;
import com.wikantik.testing.FuzzStreams;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.parser.markdown.RenderPathAccessRules;
import com.wikantik.util.TrackedText;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The facade's guarantee at span level, on seeded token soups: in whatever {@link AclDirectiveText#strip} returns, the
 * old text scan finds no directive, the render path reads no rule, and the access-rule reader ({@link AccessRules}, what
 * the wiki enforces) reads none either (all re-run on the output). The
 * fragments are the shapes that broke earlier rounds: {@code $$} math next to fences, HTML blocks and blank lines,
 * footnotes, attribute text, frontmatter, and the wrapped, upper- and lower-case, spaced, escaped, {@code DENY} and
 * {@code ALLOWED} rule shapes. Stripping
 * also never creates a frontmatter block nor destroys one, at the start of the text or of its body.
 */
class AclDirectiveTextGuaranteeFuzzTest {

    private static final int INPUTS = Fuzz.cases( 120_000 );

    private static final String[] FRAGMENTS = {
            "[{ALLOW view pZa}]", "[{ALLOW edit pZb,\n pZc}]", "[{DENY view pZd}]()", "[{ALLOW VIEW pZe}]", "[{ALLOWED edit pZf}]",
            "[{ALLOW view pZg}](x)", "[{ ALLOW edit pZh}]", "[{ALLOW edit pZi", "}]", "}]()", "]()", "[{SET x=y}]",
            "[{allow view pZj}]", "[{ ALLOW VIEW pZk}]", "[{Allow edit pZl,\n pZm}]", "\\[{ALLOW view pZn}]", "[{allow edit pZo",
            "\n$$\n", "$$", "\n$$\nx = 1\n$$\n", "  $$\n", "$", "`", "```\n", "\n```\n", "~~~\n", "<div>\n", "\n</div>\n",
            "<details>\n", "<!--", "-->", "\n[^1]: ", "[^1]", "{.c}", "{#i}", "{edit ", "---\n", "\n---\n", "x", " ", "\n",
            "\n\n", "\r\n", "\n> ", "\n- ", "    ", "[", "]", "(", ")", "\\", "\n| a |\n|---|\n| ", "," };

    /** One stream's failures (at most 10) and how many of its soups carried an enforced rule. */
    private record Found( List< String > failures, int withRules ) { }

    private static String soup( final Random random ) {
        final StringBuilder sb = new StringBuilder();
        for ( int p = random.nextInt( 16 ); p >= 0; p-- ) {
            sb.append( FRAGMENTS[ random.nextInt( FRAGMENTS.length ) ] );
        }
        return sb.toString();
    }

    /** Whether a failure was already found on this stream's own list. */
    private static boolean full( final List< String > failures ) {
        return failures.size() >= 10;
    }

    /**
     * Runs {@code cases} soups split over parallel streams ({@link FuzzStreams}; one in the gate, so the written seed
     * and case set are unchanged). Each stream owns its {@code Random}; the strips and readers it calls are pure
     * functions of their text.
     */
    private static Found soups( final long written, final int cases, final java.util.function.Function< String, String > check,
                                final boolean countRules ) {
        final List< Found > each = FuzzStreams.run( cases, ( stream, share ) -> {
            final Random random = new Random( Fuzz.seed( written + stream ) );
            final List< String > failures = new ArrayList<>();
            int withRules = 0;
            for ( int i = 0; i < share && !full( failures ); i++ ) {
                final String in = soup( random );
                final String why = check.apply( in );
                if ( why != null ) {
                    failures.add( ( FuzzStreams.STREAMS > 1 ? "stream " + stream + " " : "" ) + "#" + i + " " + why + " in=" + esc( in ) );
                }
                if ( countRules && !EnforcedAclDirectives.directives( in ).isEmpty() ) {
                    withRules++;
                }
            }
            return new Found( failures, withRules );
        } );
        return new Found( FuzzStreams.merge( each.stream().map( Found::failures ).toList(), 10 ),
                each.stream().mapToInt( Found::withRules ).sum() );
    }

    private static void assertNone( final List< String > failures ) {
        assertTrue( failures.isEmpty(), failures.size() + " violation(s), " + Fuzz.reproduce() + ":\n" + String.join( "\n", failures ) );
    }

    @Test
    void nothingEitherReadingFindsSurvivesOnSeededSoups() {
        final Found found = soups( 0x5A4E5L, INPUTS, in -> violation( in ), true );
        assertNone( found.failures() );
        assertTrue( found.withRules() > INPUTS / 10, "too few soups carry an enforced rule: " + found.withRules() );
    }

    @Test
    void theFailClosedPathLeavesNothingEitherReadingFinds() {
        // The path taken when the render path's reading cannot be had: it must hold the guarantee on its own.
        assertNone( soups( 0xFA11L, INPUTS / 4, in -> check( in, AclDirectiveText.failClosed( in, "" ) ), false ).failures() );
    }

    /**
     * The tracked strip is the strip, and its map is exact: every character it kept is the source character it maps to,
     * kept characters ascend, and the only inserted text is a line end or the empty frontmatter the strip writes itself.
     * Block numbering (BlockIds) parses the stripped text and edits the raw one through this map.
     */
    @Test
    void theTrackedStripIsTheStripWithAnExactMapBack() {
        assertNone( soups( 0x7AC4L, INPUTS / 4, in -> {
            final String why = mapProblem( in, AclDirectiveText.stripTracked( in ), AclDirectiveText.strip( in ) );
            final String closed = mapProblem( in, AclDirectiveText.failClosed( TrackedText.of( in ), "" ),
                    AclDirectiveText.failClosed( in, "" ) );
            return why != null ? why : closed != null ? "fail-closed: " + closed : null;
        }, false ).failures() );
    }

    private static String mapProblem( final String in, final TrackedText tracked, final String expected ) {
        if ( !tracked.text().equals( expected ) ) {
            return "tracked text " + esc( tracked.text() ) + " is not the strip " + esc( expected );
        }
        int last = -1;
        final StringBuilder inserted = new StringBuilder();
        for ( int i = 0; i < tracked.length(); i++ ) {
            if ( !tracked.isCopied( i ) ) {
                inserted.append( tracked.text().charAt( i ) );
                continue;
            }
            final int s = tracked.toSource( i );
            if ( s <= last || in.charAt( s ) != tracked.text().charAt( i ) ) {
                return "char " + i + " maps to source " + s + " (last " + last + ")";
            }
            last = s;
        }
        return inserted.toString().replace( "---", "" ).replace( "\r", "" ).replace( "\n", "" ).isEmpty()
                ? null : "inserted " + esc( inserted.toString() );
    }

    /** Why {@code in} breaks the guarantee, or {@code null}. */
    private static String violation( final String in ) {
        final String out;
        try {
            out = AclDirectiveText.strip( in );
        } catch ( final RuntimeException e ) {
            return "strip threw " + e;
        }
        return check( in, out );
    }

    /**
     * Why {@code out} still holds something either reading takes for a rule, or creates or destroys a frontmatter block
     * (the text's own, or one at the start of its body, which an embed renders on its own), or {@code null}.
     */
    private static String check( final String in, final String out ) {
        final String frontmatter = frontmatterChange( in, out );
        if ( frontmatter != null ) {
            return frontmatter + " out=" + esc( out );
        }
        if ( !EnforcedAclDirectives.directives( out ).isEmpty() ) {
            return "text scan still reads " + EnforcedAclDirectives.directives( out ) + " out=" + esc( out );
        }
        final List< RenderPathAccessRules.Rule > rules;
        try {
            rules = RenderPathAccessRules.find( out );
        } catch ( final RuntimeException e ) {
            return "the render path cannot read the output: " + e + " out=" + esc( out );
        }
        if ( !rules.isEmpty() ) {
            return "render path still reads " + rules + " out=" + esc( out );
        }
        final List< AccessRules.Span > enforced = AccessRules.read( out ).spans().stream()
                .filter( span -> AccessRules.isRule( span.shape() ) ).toList();
        return enforced.isEmpty() ? null : "the access-rule reader still reads " + enforced + " out=" + esc( out );
    }

    /** Whether stripping made a frontmatter block appear or disappear; an empty result (fail closed) is exempt. */
    private static String frontmatterChange( final String in, final String out ) {
        if ( out.isEmpty() ) {
            return null;
        }
        if ( startsFrontmatter( in ) != startsFrontmatter( out ) ) {
            return startsFrontmatter( in ) ? "the frontmatter was destroyed" : "a frontmatter block was created";
        }
        if ( !startsFrontmatter( bodyOf( in ) ) && startsFrontmatter( bodyOf( out ) ) ) {
            return "the body now starts a frontmatter block";
        }
        return null;
    }

    private static boolean startsFrontmatter( final String text ) {
        return FrontmatterParser.bodyOffset( text ) > 0;
    }

    private static String bodyOf( final String text ) {
        return text.substring( FrontmatterParser.bodyOffset( text ) );
    }

    private static String esc( final String s ) {
        return s.replace( "\r", "\\r" ).replace( "\n", "\\n" );
    }
}
