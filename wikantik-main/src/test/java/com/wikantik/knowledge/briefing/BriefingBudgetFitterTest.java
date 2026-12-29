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
package com.wikantik.knowledge.briefing;

import com.wikantik.api.briefing.BriefingItem;
import com.wikantik.api.briefing.ContextBriefing;
import com.wikantik.api.bundle.BundleCoverage;
import com.wikantik.api.bundle.BundleSection;
import com.wikantik.api.bundle.CitationHandle;
import com.wikantik.util.TokenEstimator;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BriefingBudgetFitterTest {

    private static final String TRIM_PREFIX = "briefing trimmed to fit budget: ";
    private static final String HEADER_ONLY = "budget below the briefing header; nothing but the header fits";

    private static BundleSection section( final int i ) {
        final String text = ( "Section " + i + " body text. " ).repeat( 200 );
        return new BundleSection( "id" + i, "Page" + i, List.of( "Heading" + i ), text, 0.9,
            new CitationHandle( "id" + i, 1, List.of( "Heading" + i ), text, "sha256:" + i ) );
    }

    private static ContextBriefing briefing( final int budget, final int sections, final int cited,
                                             final int elsewhere, final int pointers, final int standing ) {
        final List< BundleSection > secs = new ArrayList<>();
        for ( int i = 0; i < sections; i++ ) secs.add( section( i ) );
        final List< BriefingItem > items = new ArrayList<>();
        for ( int i = 0; i < standing; i++ ) {
            items.add( new BriefingItem( "Pinned" + i, "pin" + i, "Pinned " + i, "", "pin", true,
                "Pinned body. ".repeat( 60 ) ) );
        }
        for ( int i = 0; i < cited; i++ ) {
            items.add( new BriefingItem( "Cited" + i, "cit" + i, "Cited " + i, "A contract summary " + i + ".",
                "cited", false, null, "other" ) );
        }
        for ( int i = 0; i < elsewhere; i++ ) {
            items.add( new BriefingItem( "Else" + i, "els" + i, "Else " + i, "Heading " + i,
                "elsewhere", false, null, "cluster" + ( i % 3 ) ) );
        }
        for ( int i = 0; i < pointers; i++ ) {
            items.add( new BriefingItem( "Ptr" + i, "ptr" + i, "Pointer " + i, "A pointer summary " + i + ".",
                "cluster", false, null ) );
        }
        return new ContextBriefing( "q", secs, new BundleCoverage( sections, sections, 0.9, BundleCoverage.STRONG ),
            items, List.of(), budget, 0 );
    }

    private static int size( final ContextBriefing b ) {
        return TokenEstimator.estimate( MarkdownBriefingRenderer.render( b ) );
    }

    @Test
    void fitsWithinBudgetForEveryBudget() {
        for ( final int budget : new int[] { 500, 1000, 2000, 6000 } ) {
            final ContextBriefing b = briefing( budget, 6, 12, 8, 30, 0 );
            assertTrue( size( b ) > budget, "fixture must overflow budget " + budget );
            final ContextBriefing fitted = BriefingBudgetFitter.fit( b, MarkdownBriefingRenderer::render );
            assertTrue( size( fitted ) <= budget, "budget " + budget + " got " + size( fitted ) );
        }
    }

    @Test
    void untouchedWhenAlreadyWithinBudget() {
        final ContextBriefing b = briefing( 100000, 2, 2, 2, 2, 0 );
        assertSame( b, BriefingBudgetFitter.fit( b, MarkdownBriefingRenderer::render ) );
        assertTrue( b.warnings().isEmpty() );
    }

    @Test
    void nearestMatchesOutlastTheOtherPointers() {
        final ContextBriefing others = briefing( 100000, 0, 12, 8, 30, 0 );
        final List< BriefingItem > items = new ArrayList<>( others.items() );
        items.add( new BriefingItem( "Near", "near", "Near", "Heading", "nearest", false, null ) );
        final ContextBriefing b = new ContextBriefing( "q", List.of(), others.coverage(), items, List.of(), 200, 0 );
        final ContextBriefing fitted = BriefingBudgetFitter.fit( b, MarkdownBriefingRenderer::render );
        assertTrue( fitted.items().size() < items.size(), "something had to go" );
        assertTrue( fitted.items().stream().anyMatch( i -> "nearest".equals( i.origin() ) ), fitted.items().toString() );
    }

    @Test
    void trimOrderIsPointersThenElsewhereThenCitedThenSections() {
        final ContextBriefing full = briefing( 100000, 6, 12, 8, 30, 0 );
        final ContextBriefing noPointers = briefing( 100000, 6, 12, 8, 0, 0 );
        final ContextBriefing sized = briefing( size( noPointers ) + 25, 6, 12, 8, 30, 0 );
        assertTrue( size( full ) > size( noPointers ) );
        final ContextBriefing fitted = BriefingBudgetFitter.fit( sized, MarkdownBriefingRenderer::render );
        final long pointers = fitted.items().stream().filter( i -> "cluster".equals( i.origin() ) ).count();
        assertEquals( 0, pointers );
        assertEquals( 8, fitted.items().stream().filter( i -> "elsewhere".equals( i.origin() ) ).count() );
        assertEquals( 12, fitted.items().stream().filter( i -> "cited".equals( i.origin() ) ).count() );
        assertEquals( 6, fitted.sections().size() );
        assertTrue( fitted.warnings().stream().anyMatch( w -> w.equals( TRIM_PREFIX + "30 items dropped" ) ) );
    }

    @Test
    void sectionsGoBeforePinnedBodies() {
        final ContextBriefing b = briefing( 400, 3, 0, 0, 0, 2 );
        final ContextBriefing fitted = BriefingBudgetFitter.fit( b, MarkdownBriefingRenderer::render );
        assertTrue( fitted.sections().isEmpty() );
        assertEquals( List.of( "Pinned0" ), fitted.items().stream().map( BriefingItem::slug ).toList() );
    }

    @Test
    void usedTokensIsTheRenderedEstimate() {
        final ContextBriefing fitted = BriefingBudgetFitter.fit( briefing( 1000, 6, 12, 8, 30, 0 ),
            MarkdownBriefingRenderer::render );
        assertEquals( size( fitted ), fitted.usedTokens() );
    }

    @Test
    void budgetBelowHeaderKeepsHeaderAndWarns() {
        final ContextBriefing fitted = BriefingBudgetFitter.fit( briefing( 50, 6, 12, 8, 30, 2 ),
            MarkdownBriefingRenderer::render );
        final String md = MarkdownBriefingRenderer.render( fitted );
        assertFalse( md.isBlank() );
        assertTrue( md.startsWith( "# Wiki context briefing" ) );
        assertTrue( fitted.items().isEmpty() );
        assertTrue( fitted.sections().isEmpty() );
        assertTrue( fitted.warnings().contains( HEADER_ONLY ) );
    }
}
