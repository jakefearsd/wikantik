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

import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.frontmatter.ParsedPage;
import com.wikantik.parser.markdown.RenderPathAccessRules;
import com.wikantik.testing.Fuzz;
import com.wikantik.util.AclDirectiveScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * {@link AclDirectiveText#strip} is the guarantee: whatever {@link DefaultAclManager} enforces in a text is gone from
 * the result, by construction (the facade removes exactly what the ACL manager would enforce, with its parser, and
 * only then runs the conservative util pass). The cases that broke the util pass on its own — found by review — are
 * fixtures here, each checked for the invariant against the text scan of 2.4.57–2.5.5 ({@code EnforcedAclDirectives.directives}), and a
 * seeded differential run repeats the check on tens of thousands of token soups.
 */
class AclDirectiveTextTest {

    private static final String LOGIN = "alice@example.test";
    private static final String D = "[{ALLOW edit " + LOGIN + "}]";

    // ---- degenerate input

    @Test
    void nullComesBackAsNullAndATextWithoutAnOpenerAsTheSameInstance() {
        assertNull( AclDirectiveText.strip( null ) );
        assertNull( AclDirectiveText.strip( null, " " ) );
        final String plain = "# Title\n\nJust prose with a [link](x) and `code`.\n";
        assertSame( plain, AclDirectiveText.strip( plain ) );
    }

    @Test
    void aNullReplacementIsRejected() {
        assertThrows( NullPointerException.class, () -> AclDirectiveText.strip( "x", null ) );
    }

    @Test
    void pluginsAndDocumentationExamplesAreKeptByteForByteAndTheSameInstance() {
        final String text = "[{TableOfContents}]\n[{SET foo='bar'}]\nUse `" + D + "` like so:\n\n```\n" + D + "\n```\n";
        assertEquals( List.of(), EnforcedAclDirectives.directives( text ), "fixture: nothing here is enforced" );
        assertSame( text, AclDirectiveText.strip( text ) );
    }

    @Test
    void anEnforcedDirectiveGoesWithItsEmptyParenthesesAndNothingElseMoves() {
        // Alone on its line, the rule goes with the line's terminator: no blank line is left behind.
        assertEquals( "# T\r\n", AclDirectiveText.strip( "[{ALLOW view All}]()\n# T\r\n" ) );
        assertEquals( "a b", AclDirectiveText.strip( "a[{ALLOW view All}]()b", " " ) );
    }

    @Test
    void removalCannotSpliceTheSurroundingTextIntoAFreshDirective() {
        final String out = AclDirectiveText.strip( "[{ALLOW vi[{ALLOW view " + LOGIN + "}]ew bob@example.test}]" );
        assertEquals( "", out );
    }

    // ---- the cases that defeated the util pass on its own

    private static Stream< Arguments > reviewerRepros() {
        return Stream.of(
                Arguments.of( "an inline span that pairs across lines in CommonMark", "a `b\nc` " + D + " `d" ),
                Arguments.of( "backticks inside inline HTML", "<a title=\"`\">" + D + "<a title=\"`\">" ),
                Arguments.of( "backticks inside an autolink", "<http://x/`>  " + D + " <http://y/`>" ),
                Arguments.of( "a fence inside a <details> HTML block", "<details>\n```\n" + D + "\n```\n</details>\n" ),
                Arguments.of( "a fence inside a <div> HTML block", "<div>\n```\n" + D + "\n```\n</div>\n" ),
                Arguments.of( "an unclosed fence in a list item, then a later fence",
                        "- item\n  ```\n  code\n\n" + D + "\n\n- other\n  ```\n" ),
                Arguments.of( "a tilde fence whose opener holds a second tilde", "~~~x~\n" + D + "\n~~~\n" ),
                Arguments.of( "a DENY candidate starting in code reaches a real ALLOW", "`[{DENY view x` " + D ) );
    }

    @ParameterizedTest( name = "{0}" )
    @MethodSource( "reviewerRepros" )
    void everyReviewerReproLosesItsEnforcedDirective( final String label, final String body ) {
        final List< String > enforced = EnforcedAclDirectives.directives( body );
        assertTrue( enforced.contains( D ), "fixture is vacuous: the ACL manager does not enforce the directive in: " + body );

        final String out = AclDirectiveText.strip( body );

        assertInvariant( body, out );
    }

    /** The invariant, against the real {@code DefaultAclManager}: nothing it enforced in {@code body} survives in {@code out}. */
    private static void assertInvariant( final String body, final String out ) {
        for ( final String directive : EnforcedAclDirectives.directives( body ) ) {
            assertFalse( out.contains( directive ), "enforced directive survived: " + directive + "\nin: " + out );
        }
        assertEquals( List.of(), EnforcedAclDirectives.directives( out ),
                "the ACL manager still finds a directive in the output: " + out );
    }

    // ---- frontmatter changes which body regions are code: strip the FULL text, never a body alone

    private static Stream< Arguments > frontmatterThatChangesWhatIsCode() {
        return Stream.of(
                // a YAML block-scalar line opens a fence that runs past the closing --- in the full-text parse
                Arguments.of( "an opening fence inside a YAML block scalar",
                        "---\ntitle: X\nnotes: |\n  ```\n---\nIntro paragraph.\n\n```\n" + D + "\n```\n\nBody prose.\n" ),
                // the same with an HTML comment that is still open past the closing ---
                Arguments.of( "an HTML comment opened inside a YAML block scalar",
                        "---\ntitle: X\nnotes: |\n  <!--\n---\nIntro paragraph.\n\n```\n" + D + "\n```\n\nBody prose.\n" ) );
    }

    @ParameterizedTest( name = "{0}" )
    @MethodSource( "frontmatterThatChangesWhatIsCode" )
    void theBodyOfTheStrippedFullTextLosesWhatTheFullTextEnforcesEvenThoughTheBodyAloneLooksLikeDocumentation(
            final String label, final String full ) {
        final String bodyAlone = FrontmatterParser.parse( full ).body();
        assertTrue( EnforcedAclDirectives.directives( full ).contains( D ), "premise: the full text enforces the rule" );
        assertEquals( List.of(), EnforcedAclDirectives.directives( bodyAlone ),
                "premise: judged on its own, the body shows the rule inside a code fence" );
        assertTrue( AclDirectiveText.strip( bodyAlone ).contains( LOGIN ),
                "premise: stripping the body alone therefore keeps the login" );

        final ParsedPage page = AclDirectiveText.parseStripped( full );

        assertFalse( page.body().contains( LOGIN ), page.body() );
        assertTrue( page.body().contains( "Body prose." ), page.body() );
        assertEquals( "X", page.metadata().get( "title" ), "the frontmatter is parsed as before" );
    }

    @Test
    void parseStrippedReadsNullAsAnEmptyPage() {
        final ParsedPage page = AclDirectiveText.parseStripped( null );
        assertEquals( "", page.body() );
        assertTrue( page.metadata().isEmpty() );
    }

    // ---- the renderer reads a directive wrapped over several lines; the enforcement scanner does not

    @Test
    void aMultiLineDirectiveIsRemovedAlthoughTheAclManagerDoesNotEnforceItInText() {
        final String text = "[{ALLOW view All}]\n[{ALLOW edit Admin,alice@example.test,\n bob@example.test}]\nBody.";
        assertEquals( List.of( "[{ALLOW view All}]" ), EnforcedAclDirectives.directives( text ),
                "premise: only the one-line rule is enforced from the text" );

        final String out = AclDirectiveText.strip( text );

        assertEquals( "Body.", out );
    }

    @Test
    void aMultiLineDirectiveInDocumentationCodeIsKept() {
        final String text = "Example:\n\n```\n[{ALLOW edit alice@example.test,\n bob@example.test}]\n```\n";
        assertSame( text, AclDirectiveText.strip( text ) );
    }

    // ---- running time on a page with very many code spans and candidates

    @Test
    void aPageWithManyCodeSpansAndManyCandidatesIsStrippedInReasonableTime() {
        final String text = "`x` [{ALLOW view a}] ".repeat( 150_000 );
        assertTimeoutPreemptively( Duration.ofSeconds( 15 ), () -> assertEquals( "`x`  ".repeat( 150_000 ), AclDirectiveText.strip( text ) ) );
    }

    // ---- seeded differential: token soup against the real ACL manager

    private static final long SEED = 0xAC1D1EC7L;
    private static final int DEEP_SOUPS = 25_000;
    private static final Pattern SOUP_LOGIN = Pattern.compile( "u\\d+r\\d+@example\\.test" );

    private static final String[] TOKENS = {
            "`", "`", "``", "```", "````", "~~~", "~~~~", "~~~x~", "```js", "   ```", "    ```", "  ~~~",
            "\n", "\n", "\n", "\n\n", "\r\n", " ", "  ", "    ", "\t", "- ", "1. ", "> ", "  - ", "* ",
            "<details>", "</details>", "<div>", "</div>", "<!--", "-->", "<a title=\"", "\">", "<http://x/", ">", "<",
            "text ", "word", "[{TableOfContents}]", "[{SET a='b'}]", "[x](y)", "()", "\\", "`code`", "\\`" };

    @Test
    void nothingTheAclManagerEnforcesSurvivesOnSeededTokenSoup() {
        final Random random = new Random( Fuzz.seed( SEED ) );
        final int soups = Fuzz.cases( DEEP_SOUPS );
        int soupsWithEnforcedDirectives = 0;
        for ( int i = 0; i < soups; i++ ) {
            final String body = soup( random );
            final List< String > enforced = EnforcedAclDirectives.directives( body );
            if ( !enforced.isEmpty() ) {
                soupsWithEnforcedDirectives++;
            }
            final String out;
            try {
                out = AclDirectiveText.strip( body );
            } catch ( final RuntimeException e ) {
                throw new AssertionError( "strip threw for soup #" + i + " (seed " + SEED + "; " + Fuzz.reproduce() + "): " + printable( body ), e );
            }
            try {
                assertInvariant( body, out );
                for ( final String directive : enforced ) {
                    final Matcher login = SOUP_LOGIN.matcher( directive );
                    while ( login.find() ) {
                        assertFalse( out.contains( login.group() ), "login survived: " + login.group() );
                    }
                }
            } catch ( final AssertionError e ) {
                fail( "soup #" + i + " (seed " + SEED + "; " + Fuzz.reproduce() + "): " + printable( body ) + "\n" + e.getMessage() );
            }
        }
        assertTrue( soupsWithEnforcedDirectives > soups / 4,
                "the soups should often hold an enforced directive, got " + soupsWithEnforcedDirectives );
    }

    /** Token soup with uniquely numbered logins (so a surviving login names its directive). */
    private static String soup( final Random random ) {
        final int parts = 3 + random.nextInt( 22 );
        final StringBuilder sb = new StringBuilder();
        for ( int p = 0; p < parts; p++ ) {
            final int pick = random.nextInt( TOKENS.length + 6 );
            if ( pick < TOKENS.length ) {
                sb.append( TOKENS[ pick ] );
            } else {
                sb.append( directive( random, p ) );
            }
        }
        return sb.toString();
    }

    private static String directive( final Random random, final int n ) {
        final String head = random.nextInt( 4 ) == 0 ? "DENY" : "ALLOW";
        final String permission = random.nextBoolean() ? "edit" : "view";
        final String principals = "u" + n + "r" + random.nextInt( 1000 ) + "@example.test";
        return "[{" + head + " " + permission + " " + principals + "}]";
    }

    private static String printable( final String text ) {
        return text.replace( "\n", "\\n" ).replace( "\r", "\\r" ).replace( "\t", "\\t" );
    }

    // ---- the bound is fail-closed

    private static String nested( final int depth ) {
        String s = "[{ALLOW view u0@example.test}]";
        for ( int i = 1; i <= depth; i++ ) {
            s = "[{ALLOW vi" + s + "ew u" + i + "@example.test}]";
        }
        return s;
    }

    @Test
    void textThatKeepsReformingIntoDirectivesDoesNotComeBackWithOneInIt() {
        for ( final int depth : new int[]{ 3, 12, 40, 400 } ) {
            final String body = "keep " + nested( depth ) + " this";
            final String out = AclDirectiveText.strip( body );

            assertEquals( List.of(), EnforcedAclDirectives.directives( out ), "depth " + depth + ": " + out );
            assertTrue( AclDirectiveScanner.findAll( out, true ).isEmpty(), "depth " + depth + ": " + out );
            assertFalse( out.contains( "example.test" ), "depth " + depth + ": " + out );
        }
    }

    // ---- running time

    /** Stripping runs the access-rule reader every round, so the reader's linear time is stripping's too: 4x the text costs about 4x. */
    @ParameterizedTest( name = "{0}" )
    @MethodSource( "scaled" )
    void aTextBuiltToMakeAPerSpanScanQuadraticIsStrippedInLinearTime( final AclDirectiveFixtures.Scaled shape ) {
        LinearTime.assertLinear( shape.name(), shape::text, shape.baseUnits() / LinearTime.FACTOR, AclDirectiveText::strip );
    }

    static Stream< AclDirectiveFixtures.Scaled > scaled() {
        return AclDirectiveFixtures.SCALED.stream();
    }

    /** One render-path parse a round feeds both the render path's rules and the access-rule reader. */
    @Test
    void eachRoundParsesTheTextOnce() {
        final String example = "Write `[{ALLOW view Bob}]` to restrict a page.\n";
        final long before = RenderPathAccessRules.parses();
        assertEquals( example, AclDirectiveText.strip( "[{ALLOW view Admin}]\n" + example ) );
        assertEquals( 2, RenderPathAccessRules.parses() - before,
                "a round that removes the rule, a round that keeps the example: one parse each" );
    }

    /** The fail-closed check knows every spelling the reader reads as a rule: any case, any whitespace after the brace. */
    @Test
    void theFailClosedCheckFindsARuleInAnyCase() {
        for ( final String text : List.of( "[{allow view Bob}]", "[{ Allow view Bob}]", "x [{\tdeny edit Bob}] y", "[{aLLoW view Bob}]()" ) ) {
            assertTrue( DirectiveShapes.stillReadable( text ), text );
        }
        for ( final AclDirectiveFixtures.Shaped row : AclDirectiveFixtures.SHAPES ) {
            if ( AccessRules.read( row.text() ).spans().stream().anyMatch( span -> AccessRules.isRule( span.shape() ) ) ) {
                assertTrue( DirectiveShapes.stillReadable( row.text() ), row.name() );
            }
        }
        assertFalse( DirectiveShapes.stillReadable( "Plain [{TableOfContents}] text, {allow} and no closer" ) );
    }

    @Test
    void shapesThatBrokeTheOriginalExpressionCostNothing() {
        final String spaces = "[{ALLOW edit" + " ".repeat( 200_000 ) + "x";
        final String openers = "[{ALLOW edit alice ".repeat( 40_000 ) + "\nx}]";
        assertTimeoutPreemptively( Duration.ofSeconds( 10 ), () -> {
            assertSame( spaces, AclDirectiveText.strip( spaces ) );
            // The renderer reads the innermost opener as the rule (the closer's "]" closes the nearest "["): that one goes;
            // what is left has no closer, so it is no directive in any reading.
            final String out = AclDirectiveText.strip( openers );
            assertEquals( "[{ALLOW edit alice ".repeat( 39_999 ), out );
            assertEquals( List.of(), EnforcedAclDirectives.directives( out ) );
        } );
    }

    @Test
    void aLongAccessListIsStillEnforcedAndStillStripped() {
        // No length bound: a bound would silently stop enforcing (and so stop hiding) a long list.
        final String principals = ( "someone.with.a.long.name@example.test," ).repeat( 20_000 ) + "last@example.test";
        final String body = "[{ALLOW view " + principals + "}]\nBody.";
        assertEquals( 1, EnforcedAclDirectives.directives( body ).size() );
        assertEquals( "Body.", AclDirectiveText.strip( body ) );
    }

    // ---- every shape the ACL manager enforces (the render path's included) goes, and the frontmatter survives

    static Stream< AclDirectiveFixtures.Fixture > enforcementFixtures() {
        return AclDirectiveFixtures.ALL.stream();
    }

    @ParameterizedTest( name = "{0}" )
    @MethodSource( "enforcementFixtures" )
    void nothingEitherReadingFindsSurvivesAndTheFrontmatterStaysWhole( final AclDirectiveFixtures.Fixture f ) {
        final String out = AclDirectiveText.strip( f.text() );
        assertNothingReadable( out );
        if ( f.loginHidden() ) {
            assertFalse( out.contains( "example.test" ), "a rule's principals reached the reader: " + out );
        }
        assertTrue( out.contains( AclDirectiveFixtures.BODY ), out );
        assertEquals( FrontmatterParser.parse( f.text() ).metadata(), FrontmatterParser.parse( out ).metadata(),
                "the frontmatter must survive whole: " + out );
    }

    @Test
    void anUnterminatedOpenerInAFrontmatterValueNeverReachesPastTheFrontmatter() {
        // The re-review's repro: removing "[{ALLOW view ... }]" up to a body closer deleted the closing "---", the YAML
        // above it (verified_by: <login>) became body text and skipped the display-name substitution of metadata.
        final String text = "---\ntitle: Access rules\nverified_by: alice-login\nsummary: How to use [{ALLOW view and "
                + "[{DENY edit rules\n---\nUse `[{ALLOW edit Alice}]` to restrict a page.\n";
        final String out = AclDirectiveText.strip( text );
        final ParsedPage parsed = FrontmatterParser.parse( out );
        assertEquals( "alice-login", parsed.metadata().get( "verified_by" ), out );
        assertFalse( parsed.body().contains( "verified_by" ), out );
        assertSame( text, out, "nothing here is a directive" );
    }

    @Test
    void aOneLineRuleThatSwallowsTheClosingDelimiterIsRemovedButTheDelimiterStays() {
        // "[{ALLOW edit\n---\n}]" is a one-line shape (only whitespace runs cross the line ends): the ACL manager enforces
        // it (principal "---"), so it must go, and the frontmatter must still end where it did.
        final String text = "---\ntitle: X\nverified_by: alice-login\nnote: see [{ALLOW edit\n---\n}] Body.\n";
        assertEquals( 1, EnforcedAclDirectives.directives( text ).size(), "premise: the rule is enforced" );
        final String out = AclDirectiveText.strip( text );
        final ParsedPage parsed = FrontmatterParser.parse( out );
        assertEquals( "alice-login", parsed.metadata().get( "verified_by" ), out );
        assertFalse( parsed.body().contains( "verified_by" ), out );
        assertEquals( List.of(), EnforcedAclDirectives.directives( out ), out );
    }

    @Test
    void aRemovalThatWouldSpliceAnEarlierClosingDelimiterDropsTheFrontmatterInsteadOfShowingIt() {
        // "[{ALLOW view x}]---" removed leaves "---" on a line of its own: the frontmatter would end early and the YAML
        // after it (verified_by: <login>) would be read as body. Readers get no frontmatter rather than that.
        final String text = "---\ntitle: X\n[{ALLOW view x}]---\nverified_by: alice-login\n---\nBody.\n";
        final String out = AclDirectiveText.strip( text );
        assertFalse( FrontmatterParser.parse( out ).body().contains( "alice-login" ), out );
        assertFalse( out.contains( "[{ALLOW" ), out );
        assertTrue( FrontmatterParser.parse( out ).body().contains( "Body." ), out );
    }

    /** Every text of the fixture tables: each §5.3 shape, the old fixtures and the reviews' repros. */
    static Stream< Arguments > everyFixtureText() {
        return Stream.of(
                AclDirectiveFixtures.SHAPES.stream().map( r -> Arguments.of( "shape: " + r.name(), r.text() ) ),
                AclDirectiveFixtures.ALL.stream().map( f -> Arguments.of( f.name(), f.text() ) ),
                AclDirectiveFixtures.ENFORCEMENT_REPROS.stream().map( f -> Arguments.of( f.name(), f.text() ) ) )
                .flatMap( a -> a );
    }

    /** Hidden ⊇ enforced: whatever the access-rule reader reads as a rule is gone from what a reader is shown. */
    @ParameterizedTest( name = "{0}" )
    @MethodSource( "everyFixtureText" )
    void noSpanTheAccessRuleReaderEnforcesSurvivesStripping( final String label, final String text ) {
        assertNothingEnforced( AclDirectiveText.strip( text ) );
    }

    /** A wrapped rule locked for a line break inside a name still names people: it is hidden as a rule would be. */
    @Test
    void aWrappedRuleLockedForASplitNameIsHiddenToo() {
        assertEquals( "Body.\n", AclDirectiveText.strip( "[{allow edit Jane\n Bob}]\nBody.\n" ) );
    }

    /** The access-rule reader ({@link AccessRules}, what the wiki enforces) reads no rule in {@code out}. */
    static void assertNothingEnforced( final String out ) {
        final AccessRules.Reading reading = AccessRules.read( out );
        assertEquals( List.of(), reading.spans().stream().filter( s -> AccessRules.isRule( s.shape() ) ).toList(),
                "the access-rule reader still reads a rule: " + out );
    }

    /** Neither the ACL manager's text scan nor the render path reads any rule in {@code out}. */
    static void assertNothingReadable( final String out ) {
        assertEquals( List.of(), EnforcedAclDirectives.directives( out ), "the text scan still reads a rule: " + out );
        assertEquals( List.of(), RenderPathAccessRules.find( out ), "the render path still reads a rule: " + out );
    }

    static Stream< AclDirectiveFixtures.Fixture > enforcementRepros() {
        return AclDirectiveFixtures.ENFORCEMENT_REPROS.stream();
    }

    @ParameterizedTest( name = "{0}" )
    @MethodSource( "enforcementRepros" )
    void theReviewsReprosAreStrippedOfEveryRuleWithoutThrowing( final AclDirectiveFixtures.Fixture f ) {
        final String out = AclDirectiveText.strip( f.text() );
        assertNothingReadable( out );
        assertFalse( out.contains( "ALLOW view Admin" ) || out.contains( "ALLOW edit alice" ), out );
    }

    @Test
    void aRuleInADisplayMathBlockThatAFenceBreaksIsStripped() {
        // Round 1 mapped this rule's span to nothing: the render path read (and enforced) it, nothing removed it. Since #128
        // it is math source no reading takes for a rule, and the text scan calls it code (the fence line): hidden as math.
        final String out = AclDirectiveText.strip( AclDirectiveFixtures.MATH_FENCE.text() );
        assertNothingReadable( out );
        assertFalse( out.contains( LOGIN ), out );
    }

    // ---- a rule alone on its line goes with the line's terminator, so no blank line changes the page's structure

    @Test
    void aRuleAloneOnItsLineInsideAnHtmlBlockLeavesTheBlockWhole() {
        final String text = "<details>\n```\n[{ALLOW edit Admin," + LOGIN + "}]\n```\n</details>\n\nBody.\n";
        assertEquals( "<details>\n```\n```\n</details>\n\nBody.\n", AclDirectiveText.strip( text ) );
    }

    @Test
    void aRuleAloneOnItsLineKeepsItsParagraphOneParagraph() {
        assertEquals( "Intro\nMore", AclDirectiveText.strip( "Intro\n  [{ALLOW view All}]  \nMore" ) );
        assertEquals( "a\r\nb", AclDirectiveText.strip( "a\r\n[{ALLOW view All}]\r\nb" ) );
        assertEquals( "Body", AclDirectiveText.strip( "Body\n[{ALLOW view All}]" ), "on the last line the line end before it goes" );
        assertEquals( "Body", AclDirectiveText.strip( "[{ALLOW view All}] [{ALLOW edit " + LOGIN + "}]\nBody" ),
                "two rules that are all a line holds go with it" );
        assertEquals( "Intro  more", AclDirectiveText.strip( "Intro [{ALLOW view All}] more" ), "a rule inside a line leaves the line" );
        assertEquals( "Intro\nmore", AclDirectiveText.strip( "Intro\n[{ALLOW view All}]\nmore", " " ),
                "the replacement is not needed where the line end keeps the words apart" );
    }

    @Test
    void aLoneCarriageReturnBeforeARuleLineKeepsTheBlankLineAfterIt() {
        assertEquals( "A\n\nB", AclDirectiveText.strip( "A\r[{ALLOW view All}]\n\nB" ) );
    }

    // ---- removing a rule never creates a frontmatter block (nor destroys one)

    @Test
    void aRuleLineAboveTwoDelimiterLinesNeverTurnsTheTextBetweenThemIntoFrontmatter() {
        // Review repro 1: once the rule line went with its line end, the text started "---", and every reader lost the
        // two paragraphs to a frontmatter block that the page never had.
        final String text = "[{ALLOW edit Admin}]\n---\nIntro paragraph alpha.\n\nMore text beta.\n\n---\n\nRest gamma.\n";
        final String out = AclDirectiveText.strip( text );
        assertEquals( "\n---\nIntro paragraph alpha.\n\nMore text beta.\n\n---\n\nRest gamma.\n", out,
                "the rule's line end stays, so the first --- is not the text's first line" );
        assertEquals( 0, FrontmatterParser.bodyOffset( out ), out );
    }

    @Test
    void removingARuleNeverMakesUpMetadata() {
        // Review repro 2: the stripped text would have carried {type: hub, cluster: finance} to the SSR head, the
        // chunker and the agent projection, although the page has no frontmatter.
        final ParsedPage line = AclDirectiveText.parseStripped( "[{ALLOW view All}]\n---\ntype: hub\ncluster: finance\n---\nBody.\n" );
        assertEquals( Map.of(), line.metadata(), line.body() );
        assertTrue( line.body().contains( "type: hub" ), line.body() );
        // The same through a rule that is not alone on its line.
        final ParsedPage inline = AclDirectiveText.parseStripped( "[{ALLOW view All}]---\ntype: hub\n---\nBody.\n" );
        assertEquals( Map.of(), inline.metadata(), inline.body() );
        // And in a page that has frontmatter: its body (which an embed renders on its own) must not start a new block.
        final ParsedPage nested = AclDirectiveText.parseStripped(
                "---\ntitle: T\n---\n[{ALLOW view All}]\n---\ntype: hub\n---\nBody.\n" );
        assertEquals( Map.of( "title", "T" ), nested.metadata() );
        assertEquals( 0, FrontmatterParser.bodyOffset( nested.body() ), nested.body() );
    }
}
