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
package com.wikantik.mcp.tools;

import com.wikantik.TestEngine;
import com.wikantik.mcp.tools.PageCheckResult.Severity;
import com.wikantik.api.core.Page;
import com.wikantik.api.managers.PageManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PageChecksTest {

    // One engine per class: the only pages tests save have the fixed names below, and each is deleted after
    // every test, so no test can see another's page.
    private static TestEngine engine;
    private static PageManager pm;

    @BeforeAll
    static void startEngine() {
        engine = TestEngine.build();
        pm = engine.getManager( PageManager.class );
    }

    @AfterEach
    void deleteSavedPages() {
        engine.deleteQuietly( "ExistingPage", "FreshPage", "OldPage", "DraftPage", "ArchivedPage" );
    }

    @AfterAll
    static void stopEngine() {
        engine.stop();
    }

    private PageCheckContext ctx( final Map< String, Object > metadata ) {
        return new PageCheckContext( "TestPage", metadata, "", null, pm );
    }

    private PageCheckContext ctx( final Map< String, Object > metadata, final String body ) {
        return new PageCheckContext( "TestPage", metadata, body, null, pm );
    }

    // ========== SummaryCheck ==========

    @Nested
    class SummaryCheckTests {

        @Test
        void passesWithGoodSummary() {
            final PageCheck check = new PageChecks.SummaryCheck( true );
            final var results = check.check( ctx( Map.of( "summary", "A good summary that is over fifty characters long for SEO" ) ) );
            assertTrue( results.isEmpty() );
        }

        @Test
        void flagsMissingSummary() {
            final PageCheck check = new PageChecks.SummaryCheck( false );
            final var results = check.check( ctx( Map.of() ) );
            assertEquals( 1, results.size() );
            assertEquals( "missing_summary", results.get( 0 ).issue() );
            assertEquals( Severity.WARNING, results.get( 0 ).severity() );
        }

        @Test
        void flagsBlankSummary() {
            // This was a bug: old code used .isEmpty() which missed whitespace-only strings
            final PageCheck check = new PageChecks.SummaryCheck( false );
            final var results = check.check( ctx( Map.of( "summary", "   " ) ) );
            assertEquals( 1, results.size() );
            assertEquals( "missing_summary", results.get( 0 ).issue() );
        }

        @Test
        void skipsBoundsCheckWhenDisabled() {
            final PageCheck check = new PageChecks.SummaryCheck( false );
            final var results = check.check( ctx( Map.of( "summary", "Short" ) ) );
            // "Short" is < 50 chars but bounds checking is disabled
            assertTrue( results.isEmpty() );
        }

        @Test
        void handlesNonStringSummary() {
            // YAML might parse a numeric summary
            final PageCheck check = new PageChecks.SummaryCheck( true );
            final var results = check.check( ctx( Map.of( "summary", 42 ) ) );
            // "42" is 2 chars — should be flagged as too short
            assertEquals( 1, results.size() );
            assertEquals( "summary_too_short", results.get( 0 ).issue() );
        }
    }

    // ========== TagsCheck ==========

    @Nested
    class TagsCheckTests {

        @Test
        void passesWithTags() {
            final var results = new PageChecks.TagsCheck().check(
                    ctx( Map.of( "tags", List.of( "ai", "ml" ) ) ) );
            assertTrue( results.isEmpty() );
        }

        @Test
        void flagsMissingTags() {
            final var results = new PageChecks.TagsCheck().check( ctx( Map.of() ) );
            assertEquals( 1, results.size() );
            assertEquals( "no_tags", results.get( 0 ).issue() );
        }

        @Test
        void flagsEmptyTagsList() {
            final var results = new PageChecks.TagsCheck().check(
                    ctx( Map.of( "tags", List.of() ) ) );
            assertEquals( 1, results.size() );
        }

        @Test
        void flagsNonListTags() {
            // A string value for tags should still trigger the check
            final var results = new PageChecks.TagsCheck().check(
                    ctx( Map.of( "tags", "just-a-string" ) ) );
            assertEquals( 1, results.size() );
        }
    }

    // ========== HubRelatedCheck ==========

    @Nested
    class HubRelatedCheckTests {

        @Test
        void skipsNonHubPages() {
            final var results = new PageChecks.HubRelatedCheck( false ).check(
                    ctx( Map.of( "type", "article" ) ) );
            assertTrue( results.isEmpty() );
        }

        @Test
        void flagsHubWithNoRelated() {
            final var results = new PageChecks.HubRelatedCheck( false ).check(
                    ctx( Map.of( "type", "hub" ) ) );
            assertEquals( 1, results.size() );
            assertEquals( "hub_empty_related", results.get( 0 ).issue() );
        }

        @Test
        void passesHubWithRelated() {
            final var results = new PageChecks.HubRelatedCheck( false ).check(
                    ctx( Map.of( "type", "hub", "related", List.of( "PageA" ) ) ) );
            assertTrue( results.isEmpty() );
        }

        @Test
        void verifyExistenceFlagsMissingPages() throws Exception {
            engine.saveText( "ExistingPage", "Content." );
            final var check = new PageChecks.HubRelatedCheck( true );
            final var results = check.check( ctx(
                    Map.of( "type", "hub", "related", List.of( "ExistingPage", "NonExistentPage" ) ) ) );
            assertEquals( 1, results.size() );
            assertEquals( "hub_related_missing", results.get( 0 ).issue() );
            assertTrue( results.get( 0 ).detail().contains( "NonExistentPage" ) );
        }
    }

    // ========== DateCheck ==========

    @Nested
    class DateCheckTests {

        @Test
        void passesWithDate() {
            final var results = new PageChecks.DateCheck().check(
                    ctx( Map.of( "date", "2026-03-20" ) ) );
            assertTrue( results.isEmpty() );
        }

        @Test
        void flagsMissingDate() {
            final var results = new PageChecks.DateCheck().check( ctx( Map.of() ) );
            assertEquals( 1, results.size() );
            assertEquals( "no_date", results.get( 0 ).issue() );
        }
    }

    // ========== ClusterTypeCheck ==========

    @Nested
    class ClusterTypeCheckTests {

        @Test
        void passesWithBothClusterAndType() {
            final var results = new PageChecks.ClusterTypeCheck().check(
                    ctx( Map.of( "cluster", "tech", "type", "article" ) ) );
            assertTrue( results.isEmpty() );
        }

        @Test
        void flagsClusterWithoutType() {
            final var results = new PageChecks.ClusterTypeCheck().check(
                    ctx( Map.of( "cluster", "tech" ) ) );
            assertEquals( 1, results.size() );
            assertEquals( "cluster_without_type", results.get( 0 ).issue() );
        }

        @Test
        void passesWithoutCluster() {
            final var results = new PageChecks.ClusterTypeCheck().check( ctx( Map.of() ) );
            assertTrue( results.isEmpty() );
        }
    }

    // ========== MetadataFieldsCheck ==========

    @Nested
    class MetadataFieldsCheckTests {

        @Test
        void passesWhenAllFieldsPresent() {
            final var check = new PageChecks.MetadataFieldsCheck( Set.of( "type", "tags" ) );
            final var results = check.check( ctx(
                    Map.of( "type", "article", "tags", List.of( "ai" ) ) ) );
            assertTrue( results.isEmpty() );
        }

        @Test
        void flagsMissingFields() {
            final var check = new PageChecks.MetadataFieldsCheck( Set.of( "type", "tags", "summary" ) );
            final var results = check.check( ctx( Map.of( "type", "article" ) ) );
            assertEquals( 2, results.size() );
        }

        @Test
        void flagsBlankStringAsEmpty() {
            final var check = new PageChecks.MetadataFieldsCheck( Set.of( "summary" ) );
            final var results = check.check( ctx( Map.of( "summary", "   " ) ) );
            assertEquals( 1, results.size() );
            assertEquals( "missing_summary", results.get( 0 ).issue() );
        }

        @Test
        void flagsEmptyListAsEmpty() {
            final var check = new PageChecks.MetadataFieldsCheck( Set.of( "tags" ) );
            final var results = check.check( ctx( Map.of( "tags", List.of() ) ) );
            assertEquals( 1, results.size() );
        }

        @Test
        void generatesAutoFixForStatus() {
            final var check = new PageChecks.MetadataFieldsCheck(
                    Set.of( "status" ), true, "tech" );
            final var results = check.check( ctx( Map.of() ) );
            assertEquals( 1, results.size() );
            assertNotNull( results.get( 0 ).autoFix() );
            assertEquals( "set_metadata", results.get( 0 ).autoFix().get( "action" ) );
            assertEquals( "active", results.get( 0 ).autoFix().get( "proposedValue" ) );
        }
    }

    // ========== Retrieval Checks ==========

    private static PageCheckContext ctx( final String name, final Map< String, Object > meta, final String body ) {
        return new PageCheckContext( name, meta, body == null ? "" : body, null, null );
    }

    @Test
    void summarySpecificity_flagsMissingRestatementAndThinSummaries() {
        var c = new PageChecks.SummarySpecificityCheck();
        assertEquals( "summary_missing_for_retrieval",
            c.check( ctx( "P", Map.of(), "" ) ).get( 0 ).issue() );
        assertEquals( "summary_restates_title",
            c.check( ctx( "P", Map.of( "title", "Hybrid Retrieval", "summary", "hybrid retrieval" ), "" ) )
             .get( 0 ).issue() );
        assertEquals( "summary_low_specificity",
            c.check( ctx( "P", Map.of( "title", "T", "summary", "A short blurb here" ), "" ) )
             .get( 0 ).issue() );
        assertTrue( c.check( ctx( "P", Map.of( "title", "T",
            "summary", "BM25 plus dense vector retrieval fused with reciprocal rank fusion for section recall" ) , "" ) ).isEmpty() );
    }

    @Test
    void headingQuality_flagsGenericHeadingsAndNoHeadings() {
        var c = new PageChecks.HeadingQualityCheck();
        assertEquals( "no_headings",
            c.check( ctx( "P", Map.of(), "Just a paragraph, no headings at all." ) ).get( 0 ).issue() );
        var generic = c.check( ctx( "P", Map.of(), "## Overview\ntext\n## Tuning The Reranker\nmore" ) );
        assertEquals( 1, generic.size() );
        assertEquals( "generic_heading", generic.get( 0 ).issue() );
        assertTrue( c.check( ctx( "P", Map.of(),
            "## Tuning The Reranker\ntext\n### Cross-Encoder Latency\nmore" ) ).isEmpty() );
    }

    @Test
    void headingQuality_ignoresHeadingsInsideCodeFences() {
        var c = new PageChecks.HeadingQualityCheck();
        assertTrue( c.check( ctx( "P", Map.of(),
            "## Real Section\n```\n# Overview\n```\nbody" ) ).isEmpty() );
    }

    @Test
    void clusterPresent_flagsMissingAndNonKebab() {
        var c = new PageChecks.ClusterPresentCheck();
        assertEquals( "cluster_missing_for_retrieval",
            c.check( ctx( "P", Map.of(), "" ) ).get( 0 ).issue() );
        assertEquals( "cluster_not_kebab",
            c.check( ctx( "P", Map.of( "cluster", "Hybrid Retrieval" ), "" ) ).get( 0 ).issue() );
        assertTrue( c.check( ctx( "P", Map.of( "cluster", "hybrid-retrieval/eu" ), "" ) ).isEmpty() );
    }

    @Test
    void titleSpecificity_flagsMissingAndSlugEcho() {
        var c = new PageChecks.TitleSpecificityCheck();
        assertEquals( "title_missing",
            c.check( ctx( "HybridRetrieval", Map.of(), "" ) ).get( 0 ).issue() );
        assertEquals( "title_equals_slug",
            c.check( ctx( "HybridRetrieval", Map.of( "title", "HybridRetrieval" ), "" ) ).get( 0 ).issue() );
        assertTrue( c.check( ctx( "HybridRetrieval", Map.of( "title", "Hybrid Retrieval" ), "" ) ).isEmpty() );
    }

    // ========== StalenessCheck ==========

    @Nested
    class StalenessCheckTests {

        @Test
        void passesRecentPage() throws Exception {
            engine.saveText( "FreshPage", "---\nstatus: active\n---\nBody." );
            final var page = pm.getPage( "FreshPage" );
            final var ctx = new PageCheckContext( "FreshPage",
                    Map.of( "status", "active" ), "", page, pm );

            final var check = new PageChecks.StalenessCheck( 90, 30 );
            final var results = check.check( ctx );
            assertTrue( results.isEmpty() );
        }

        @Test
        void flagsStalePage() throws Exception {
            engine.saveText( "OldPage", "---\nstatus: active\n---\nBody." );
            final var page = pm.getPage( "OldPage" );
            // Simulate a page modified 100 days ago by using a fixed "now" in the future
            final Instant futureNow = Instant.now().plus( 100, ChronoUnit.DAYS );
            final var ctx = new PageCheckContext( "OldPage",
                    Map.of( "status", "active" ), "", page, pm );

            final var check = new PageChecks.StalenessCheck( 90, 30, futureNow );
            final var results = check.check( ctx );
            assertEquals( 1, results.size() );
            assertEquals( "stale", results.get( 0 ).issue() );
            assertEquals( Severity.SUGGESTION, results.get( 0 ).severity() );
        }

        @Test
        void flagsStalledDraft() throws Exception {
            engine.saveText( "DraftPage", "---\nstatus: draft\n---\nBody." );
            final var page = pm.getPage( "DraftPage" );
            final Instant futureNow = Instant.now().plus( 45, ChronoUnit.DAYS );
            final var ctx = new PageCheckContext( "DraftPage",
                    Map.of( "status", "draft" ), "", page, pm );

            final var check = new PageChecks.StalenessCheck( 90, 30, futureNow );
            final var results = check.check( ctx );
            assertEquals( 1, results.size() );
            assertEquals( "stalled_draft", results.get( 0 ).issue() );
        }

        @Test
        void exemptArchivedPages() throws Exception {
            engine.saveText( "ArchivedPage", "---\nstatus: archived\n---\nBody." );
            final var page = pm.getPage( "ArchivedPage" );
            final Instant futureNow = Instant.now().plus( 365, ChronoUnit.DAYS );
            final var ctx = new PageCheckContext( "ArchivedPage",
                    Map.of( "status", "archived" ), "", page, pm );

            final var check = new PageChecks.StalenessCheck( 90, 30, futureNow );
            final var results = check.check( ctx );
            assertTrue( results.isEmpty() );
        }
    }

    // ========== boundary pins ==========

    private static String issueOf( final java.util.List< PageCheckResult > r ) {
        return r.isEmpty() ? null : r.get( 0 ).issue();
    }

    @Test
    void summaryLengthBoundariesAreFortyNineFiftyOneSixtyAndOneSixtyOne() {
        final PageCheck check = new PageChecks.SummaryCheck( true );
        final int[] lengths = { 49, 50, 160, 161 };
        final String[] expected = { "summary_too_short", null, null, "summary_too_long" };
        for ( int i = 0; i < lengths.length; i++ ) {
            assertEquals( expected[ i ], issueOf( check.check( ctx( Map.of( "summary", "s".repeat( lengths[ i ] ) ) ) ) ),
                    "length " + lengths[ i ] );
        }
    }

    @Test
    void summaryLengthIsMeasuredAfterStrippingWhitespace() {
        final PageCheck check = new PageChecks.SummaryCheck( true );
        assertNull( issueOf( check.check( ctx( Map.of( "summary", "  " + "s".repeat( 50 ) + "  " ) ) ) ) );
    }

    @Test
    void summarySpecificityNeedsAtLeastSixWords() {
        final var c = new PageChecks.SummarySpecificityCheck();
        assertEquals( "summary_low_specificity",
            issueOf( c.check( ctx( "P", Map.of( "title", "T", "summary", "five words are not enough" ), "" ) ) ) );
        assertNull( issueOf( c.check( ctx( "P", Map.of( "title", "T", "summary", "exactly six words are just enough" ), "" ) ) ) );
        assertEquals( "summary_missing_for_retrieval", issueOf( c.check( ctx( "P", Map.of( "summary", "   " ), "" ) ) ) );
        assertEquals( "summary_restates_title",
            issueOf( c.check( ctx( "P", Map.of( "title", "Hybrid Retrieval", "summary", "hybrid retrieval" ), "" ) ) ) );
    }

    @Test
    void aHubWhoseRelatedIsAnEmptyListOrNotAListIsFlagged() {
        final var check = new PageChecks.HubRelatedCheck( false );
        assertEquals( "hub_empty_related", issueOf( check.check( ctx( Map.of( "type", "hub", "related", List.of() ) ) ) ) );
        assertEquals( "hub_empty_related", issueOf( check.check( ctx( Map.of( "type", "hub", "related", "PageA" ) ) ) ) );
    }

    @Test
    void hubRelatedExistenceIsNotCheckedWithoutAPageManager() {
        final var check = new PageChecks.HubRelatedCheck( true );
        final var noPm = new PageCheckContext( "Hub", Map.of( "type", "hub", "related", List.of( "Nowhere" ) ), "", null, null );
        assertTrue( check.check( noPm ).isEmpty() );
    }

    @Test
    void headingsInsideTildeFencesAreIgnoredAndAFenceClosesAgain() {
        final var c = new PageChecks.HeadingQualityCheck();
        assertTrue( c.check( ctx( "P", Map.of(), "## Real Section\n~~~\n# Overview\n~~~\nbody" ) ).isEmpty() );
        final var afterFence = c.check( ctx( "P", Map.of(), "## Real\n```\n# x\n```\n## Summary\ntext" ) );
        assertEquals( "generic_heading", issueOf( afterFence ), "a heading after the closed fence counts again" );
    }

    @Test
    void aBlankBodyHasNoHeadings() {
        final var c = new PageChecks.HeadingQualityCheck();
        assertEquals( "no_headings", issueOf( c.check( ctx( "P", Map.of(), "   \n " ) ) ) );
    }

    @Test
    void aRepeatedGenericHeadingIsReportedOnce() {
        final var c = new PageChecks.HeadingQualityCheck();
        assertEquals( 1, c.check( ctx( "P", Map.of(), "## Overview\na\n## overview\nb" ) ).size() );
    }

    @Test
    void titleAndSummaryCheckersTreatBlankAsMissing() {
        assertEquals( "title_missing", issueOf( new PageChecks.TitleSpecificityCheck().check(
            ctx( "P", Map.of( "title", "  " ), "" ) ) ) );
    }

    private static Page pageModifiedDaysAgo( final long days, final Instant now ) {
        final Page page = org.mockito.Mockito.mock( Page.class );
        org.mockito.Mockito.when( page.getLastModified() ).thenReturn(
            java.util.Date.from( now.minus( days, ChronoUnit.DAYS ).minusSeconds( 60 ) ) );
        return page;
    }

    @Test
    void stalenessFiresStrictlyBeyondTheWindowAndTheDraftWindow() {
        final Instant now = Instant.parse( "2026-11-26T12:00:00Z" );
        final var check = new PageChecks.StalenessCheck( 90, 30, now );
        final Object[][] cases = {
            { "active", 90L, null }, { "active", 91L, "stale" },
            { "draft", 30L, null }, { "draft", 31L, "stalled_draft" },
            { null, 90L, null }, { null, 91L, "stale" },
        };
        for ( final Object[] c : cases ) {
            final Map< String, Object > meta = c[ 0 ] == null ? Map.of() : Map.of( "status", c[ 0 ] );
            final var ctx = new PageCheckContext( "P", meta, "", pageModifiedDaysAgo( ( Long ) c[ 1 ], now ), null );
            assertEquals( c[ 2 ], issueOf( check.check( ctx ) ), c[ 0 ] + " / " + c[ 1 ] + " days" );
        }
    }

    @Test
    void aDraftIsOnlyJudgedByTheDraftWindowNotTheGeneralOne() {
        final Instant now = Instant.parse( "2026-11-26T12:00:00Z" );
        final var check = new PageChecks.StalenessCheck( 10, 100, now );
        final var ctx = new PageCheckContext( "P", Map.of( "status", "draft" ), "", pageModifiedDaysAgo( 50, now ), null );
        assertTrue( check.check( ctx ).isEmpty(), "50 days is past the general window but inside the draft window" );
    }

    @Test
    void stalenessIsSkippedWithoutAPageOrALastModifiedDate() {
        final Instant now = Instant.parse( "2026-11-26T12:00:00Z" );
        final var check = new PageChecks.StalenessCheck( 1, 1, now );
        assertTrue( check.check( new PageCheckContext( "P", Map.of(), "", null, null ) ).isEmpty() );
        final Page undated = org.mockito.Mockito.mock( Page.class );
        assertTrue( check.check( new PageCheckContext( "P", Map.of(), "", undated, null ) ).isEmpty() );
    }
}
