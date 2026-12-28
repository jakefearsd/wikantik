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
package com.wikantik.knowledge.currency;

import com.wikantik.api.core.Page;
import com.wikantik.api.livevalues.LiveValues;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.api.pagegraph.Verification;
import com.wikantik.knowledge.chunking.ChangeNotes.Note;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Date;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PageCurrencyTest {

    private static final List< String > SECTION = List.of( "Log", "SA-86" );
    private static final Note NOTE = new Note( false, "Changed by SA-87: moved." );
    private static final String TEXT = "---\nsummary: Changed by nobody\n---\n# Log\n\n## SA-86\n\n> **Changed by SA-87**: moved.\n\nBody.\n";

    private final PageManager pages = mock( PageManager.class );
    private final StructuralIndexService index = mock( StructuralIndexService.class );
    private final PageCurrency currency = PageCurrency.of( pages, index, () -> null );

    @BeforeEach
    void aPage() {
        final Page page = mock( Page.class );
        when( page.getLastModified() ).thenReturn( Date.from( Instant.parse( "2026-12-27T23:30:00Z" ) ) );
        when( pages.getPageWithoutMetadata( eq( "Log" ), anyInt() ) ).thenReturn( page );
        when( pages.getPureText( eq( "Log" ), anyInt() ) ).thenReturn( TEXT );
        when( index.resolveCanonicalIdFromSlug( anyString() ) ).thenReturn( Optional.empty() );
    }

    @Test
    void notesAndDatesOfAPage() {
        when( index.resolveCanonicalIdFromSlug( "Log" ) ).thenReturn( Optional.of( "01LOG" ) );
        when( index.verificationOf( "01LOG" ) ).thenReturn( Optional.of(
                new Verification( Instant.parse( "2026-10-24T08:00:00Z" ), "alice", null, null ) ) );

        assertEquals( List.of( NOTE ), currency.notes( "Log", SECTION ) );
        assertEquals( List.of(), currency.notes( "Log", List.of( "Log" ) ) );
        assertEquals( Optional.of( LocalDate.of( 2026, 12, 27 ) ), currency.edited( "Log" ) );
        assertEquals( Optional.of( LocalDate.of( 2026, 10, 24 ) ), currency.verified( "Log" ) );
    }

    @Test
    void aPageNobodyVerifiedHasNoVerifiedDate() {
        assertEquals( Optional.empty(), currency.verified( "Log" ) );
        when( index.resolveCanonicalIdFromSlug( "Log" ) ).thenReturn( Optional.of( "01LOG" ) );
        when( index.verificationOf( "01LOG" ) ).thenReturn( Optional.of( Verification.unverified() ) );
        assertEquals( Optional.empty(), currency.verified( "Log" ) );
        assertEquals( Optional.empty(), PageCurrency.of( pages, null, () -> null ).verified( "Log" ) );
    }

    @Test
    void anEditShowsAtOnce() {
        currency.notes( "Log", SECTION );
        when( pages.getPureText( eq( "Log" ), anyInt() ) ).thenReturn( TEXT.replace( "SA-87", "SA-88" ) );
        assertEquals( List.of( new Note( false, "Changed by SA-88: moved." ) ), currency.notes( "Log", SECTION ) );
    }

    @Test
    void aHeadingWithALiveValueIsMatchedAsItIsShown() {
        final LiveValues live = mock( LiveValues.class );
        when( live.expandBody( anyString() ) ).thenAnswer( i -> i.getArgument( 0, String.class ).replace( "SA-86", "SA-86 on 2.11" ) );
        assertEquals( List.of( NOTE ), PageCurrency.of( pages, index, () -> live ).notes( "Log", List.of( "Log", "SA-86 on 2.11" ) ) );
    }

    @Test
    void aMissingOrUnreadablePageIsJustUnknown() {
        when( pages.getPageWithoutMetadata( eq( "Broken" ), anyInt() ) ).thenThrow( new IllegalStateException( "disk" ) );
        for ( final String slug : List.of( "Missing", "Broken" ) ) {
            assertEquals( List.of(), currency.notes( slug, SECTION ) );
            assertEquals( Optional.empty(), currency.edited( slug ) );
            assertEquals( Optional.empty(), currency.verified( slug ) );
        }
        assertEquals( Optional.empty(), PageCurrency.of( null, index, () -> null ).edited( "Log" ) );
    }

    /** One response asks about a page many times; a broken page must then warn once, not per question. */
    @Test
    void aSnapshotReadsEachPageOnce() {
        final PageCurrency once = currency.snapshot();
        for ( int i = 0; i < 3; i++ ) {
            once.notes( "Log", SECTION );
            once.edited( "Log" );
            once.verified( "Missing" );
        }
        verify( pages, times( 1 ) ).getPageWithoutMetadata( eq( "Log" ), anyInt() );
        verify( pages, times( 1 ) ).getPageWithoutMetadata( eq( "Missing" ), anyInt() );
    }
}
