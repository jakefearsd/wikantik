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
package com.wikantik.api.pages;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Map;

import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.core.Page;
import com.wikantik.api.managers.PageManager;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PageSaveHelperTest {

    private PageSaveHelper newHelper( final PageManager pm ) {
        return new PageSaveHelper( mock( Engine.class ), pm );
    }

    /**
     * Mirrors what DefaultPageManager does: evaluates the guard against the current page/text, then performs the
     * two-argument save and reports the page as it stands afterwards. (A bare mock would return a null outcome.)
     */
    private static void stubSave( final PageManager pm, final String name ) throws Exception {
        when( pm.saveText( any(), any(), any( SaveGuard.class ) ) ).thenAnswer( inv -> {
            final Context ctx = inv.getArgument( 0 ); // null: the test SPI creates no contexts
            inv.< SaveGuard >getArgument( 2 ).check( pm.getPage( name ),
                    pm.getPureText( name, PageProvider.LATEST_VERSION ) );
            pm.saveText( ctx, inv.getArgument( 1 ) );
            final Page after = pm.getPage( name );
            return new SaveOutcome( after, after == null ? 0 : after.getVersion(), false );
        } );
    }

    /** As {@link #stubSave} but never reads the stored text (for tests asserting it is not consulted). */
    private static void stubPlainSave( final PageManager pm, final String name ) throws Exception {
        when( pm.saveText( any(), any(), any( SaveGuard.class ) ) ).thenAnswer( inv -> {
            final Context ctx = inv.getArgument( 0 ); // null: the test SPI creates no contexts
            pm.saveText( ctx, inv.getArgument( 1 ) );
            final Page after = pm.getPage( name );
            return new SaveOutcome( after, after == null ? 0 : after.getVersion(), false );
        } );
    }

    // --- computeContentHash ------------------------------------------------

    @Test
    void computeContentHashMatchesKnownSha256Vectors() {
        assertEquals( "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                PageSaveHelper.computeContentHash( "" ) );
        assertEquals( "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                PageSaveHelper.computeContentHash( "abc" ) );
    }

    @Test
    void computeContentHashIsDeterministicAndInputSensitive() {
        assertEquals( PageSaveHelper.computeContentHash( "hello world" ),
                PageSaveHelper.computeContentHash( "hello world" ) );
        assertNotEquals( PageSaveHelper.computeContentHash( "hello world" ),
                PageSaveHelper.computeContentHash( "hello worle" ) );
    }

    // --- mergeMetadata -----------------------------------------------------

    @Test
    void mergeMetadataReturnsCallerMetadataWhenNoExistingPage() {
        final PageManager pm = mock( PageManager.class );
        when( pm.getPureText( eq( "Fresh" ), anyInt() ) ).thenReturn( null );
        final Map< String, Object > caller = Map.of( "title", "New" );

        assertSame( caller, newHelper( pm ).mergeMetadata( pm, "Fresh", caller ) );
    }

    @Test
    void mergeMetadataReturnsCallerMetadataWhenExistingPageEmpty() {
        final PageManager pm = mock( PageManager.class );
        when( pm.getPureText( eq( "Empty" ), anyInt() ) ).thenReturn( "" );
        final Map< String, Object > caller = Map.of( "title", "New" );

        assertSame( caller, newHelper( pm ).mergeMetadata( pm, "Empty", caller ) );
    }

    @Test
    void mergeMetadataReturnsCallerMetadataWhenExistingPageHasNoFrontmatter() {
        final PageManager pm = mock( PageManager.class );
        when( pm.getPureText( eq( "Plain" ), anyInt() ) ).thenReturn( "Just a body, no frontmatter." );
        final Map< String, Object > caller = Map.of( "title", "New" );

        assertSame( caller, newHelper( pm ).mergeMetadata( pm, "Plain", caller ) );
    }

    @Test
    void mergeMetadataMergesExistingFrontmatterWithCallerWinningConflicts() {
        final PageManager pm = mock( PageManager.class );
        when( pm.getPureText( eq( "Doc" ), anyInt() ) )
                .thenReturn( "---\ntitle: Old Title\ncluster: Reference\n---\nbody text" );

        final Map< String, Object > merged = newHelper( pm ).mergeMetadata(
                pm, "Doc", Map.of( "title", "New Title", "extra", "added" ) );

        assertEquals( "New Title", merged.get( "title" ) );   // caller overrides existing
        assertEquals( "Reference", merged.get( "cluster" ) ); // existing-only field preserved
        assertEquals( "added", merged.get( "extra" ) );       // caller-only field added
    }

    // --- saveText: optimistic locking ---------------------------------------------

    @Test
    void saveTextThrowsVersionConflictWhenExpectedVersionMismatches() throws Exception {
        final PageManager pm = mock( PageManager.class );
        stubSave( pm, "Doc" );
        final Page current = mock( Page.class );
        when( current.getVersion() ).thenReturn( 4 );
        when( pm.getPage( "Doc" ) ).thenReturn( current );

        final SaveOptions options = SaveOptions.builder().expectedVersion( 3 ).build();

        final VersionConflictException ex = assertThrows( VersionConflictException.class,
                () -> newHelper( pm ).saveText( "Doc", "body", options ) );

        assertEquals( 4, ex.getCurrentVersion() );
        assertEquals( 3, ex.getExpectedVersion() );
        assertFalse( ex.isHashConflict() );
        verify( pm, never() ).saveText( any(), any() );
    }

    @Test
    void expectAbsentWithAnExistingPageIsAVersionConflict() throws Exception {
        final PageManager pm = mock( PageManager.class );
        stubSave( pm, "Taken" );
        final Page current = mock( Page.class );
        when( current.getVersion() ).thenReturn( 2 );
        when( pm.getPage( "Taken" ) ).thenReturn( current );

        final SaveOptions options = SaveOptions.builder().expectAbsent( true ).build();

        final VersionConflictException ex = assertThrows( VersionConflictException.class,
                () -> newHelper( pm ).saveText( "Taken", "body", options ) );

        assertEquals( 2, ex.getCurrentVersion() );
        assertEquals( 0, ex.getExpectedVersion() );
        assertFalse( ex.isHashConflict() );
        verify( pm, never() ).saveText( any(), any() );
    }

    @Test
    void expectAbsentWithNoPageSaves() throws Exception {
        final PageManager pm = mock( PageManager.class );
        stubSave( pm, "Free" );
        final Page saved = mock( Page.class );
        when( pm.getPage( eq( "Free" ) ) ).thenReturn( null, saved );

        final Page result = newHelper( pm ).saveText( "Free", "body", SaveOptions.builder().expectAbsent( true ).build() );

        assertSame( saved, result );
        verify( pm ).saveText( any(), eq( "body" ) );
    }

    @Test
    void saveTextSkipsVersionCheckWhenPageDoesNotExistYet() throws Exception {
        final PageManager pm = mock( PageManager.class );
        stubSave( pm, "NewPage" );
        final Page saved = mock( Page.class );
        when( pm.getPage( eq( "NewPage" ) ) ).thenReturn( null, saved ); // null before save, saved after

        final SaveOptions options = SaveOptions.builder().expectedVersion( 5 ).build();

        final Page result = newHelper( pm ).saveText( "NewPage", "body", options );

        assertSame( saved, result );
        verify( pm ).saveText( any(), eq( "body" ) );
    }

    @Test
    void saveTextThrowsVersionConflictOnContentHashMismatch() throws Exception {
        final PageManager pm = mock( PageManager.class );
        stubSave( pm, "Doc" );
        when( pm.getPureText( eq( "Doc" ), anyInt() ) ).thenReturn( "current text" );

        final SaveOptions options = SaveOptions.builder()
                .expectedContentHash( PageSaveHelper.computeContentHash( "stale text" ) )
                .build();

        final VersionConflictException ex = assertThrows( VersionConflictException.class,
                () -> newHelper( pm ).saveText( "Doc", "body", options ) );

        assertTrue( ex.isHashConflict() );
        verify( pm, never() ).saveText( any(), any() );
    }

    @Test
    void saveTextComputesHashAgainstEmptyBodyWhenNoExistingText() throws Exception {
        // pm.getPureText returns null (page has no prior text) — the hash comparison must
        // treat that as an empty string rather than NPE-ing on it.
        final PageManager pm = mock( PageManager.class );
        stubSave( pm, "New" );
        when( pm.getPureText( eq( "New" ), anyInt() ) ).thenReturn( null );
        final Page saved = mock( Page.class );
        when( pm.getPage( "New" ) ).thenReturn( saved );

        final SaveOptions options = SaveOptions.builder()
                .expectedContentHash( PageSaveHelper.computeContentHash( "" ) )
                .build();

        final Page result = newHelper( pm ).saveText( "New", "body", options );

        assertSame( saved, result );
        verify( pm ).saveText( any(), eq( "body" ) );
    }

    @Test
    void saveTextProceedsWhenContentHashMatches() throws Exception {
        final PageManager pm = mock( PageManager.class );
        stubSave( pm, "Doc" );
        when( pm.getPureText( eq( "Doc" ), anyInt() ) ).thenReturn( "current text" );
        final Page saved = mock( Page.class );
        when( pm.getPage( "Doc" ) ).thenReturn( saved );

        final SaveOptions options = SaveOptions.builder()
                .expectedContentHash( PageSaveHelper.computeContentHash( "current text" ) )
                .build();

        final Page result = newHelper( pm ).saveText( "Doc", "new body", options );

        assertSame( saved, result );
        verify( pm ).saveText( any(), eq( "new body" ) );
    }

    // --- saveText: metadata / frontmatter -------------------------------------------

    @Test
    void saveTextWithNoMetadataPassesBodyTextUnchanged() throws Exception {
        final PageManager pm = mock( PageManager.class );
        stubSave( pm, "Plain" );
        when( pm.getPage( "Plain" ) ).thenReturn( mock( Page.class ) );

        newHelper( pm ).saveText( "Plain", "just the body, no frontmatter", SaveOptions.builder().build() );

        final ArgumentCaptor< String > textCaptor = ArgumentCaptor.forClass( String.class );
        verify( pm ).saveText( any(), textCaptor.capture() );
        assertEquals( "just the body, no frontmatter", textCaptor.getValue() );
    }

    @Test
    void saveTextWithReplaceMetadataTrueUsesOnlyGivenMetadata() throws Exception {
        final PageManager pm = mock( PageManager.class );
        stubPlainSave( pm, "Doc" );
        when( pm.getPage( "Doc" ) ).thenReturn( mock( Page.class ) );

        final SaveOptions options = SaveOptions.builder()
                .metadata( Map.of( "title", "Brand New" ) )
                .replaceMetadata( true )
                .build();

        newHelper( pm ).saveText( "Doc", "body text", options );

        // replaceMetadata=true must skip mergeMetadata entirely — no read of existing frontmatter.
        verify( pm, never() ).getPureText( eq( "Doc" ), anyInt() );
        final ArgumentCaptor< String > textCaptor = ArgumentCaptor.forClass( String.class );
        verify( pm ).saveText( any(), textCaptor.capture() );
        assertTrue( textCaptor.getValue().startsWith( "---" ) );
        assertTrue( textCaptor.getValue().contains( "Brand New" ) );
        assertTrue( textCaptor.getValue().contains( "body text" ) );
    }

    @Test
    void saveTextWithMergeMetadataMergesExistingFrontmatter() throws Exception {
        final PageManager pm = mock( PageManager.class );
        stubSave( pm, "Doc" );
        when( pm.getPage( "Doc" ) ).thenReturn( mock( Page.class ) );
        when( pm.getPureText( eq( "Doc" ), anyInt() ) )
                .thenReturn( "---\ntitle: Old Title\ncluster: Reference\n---\nold body" );

        final SaveOptions options = SaveOptions.builder()
                .metadata( Map.of( "title", "New Title" ) )
                .replaceMetadata( false )
                .build();

        newHelper( pm ).saveText( "Doc", "new body", options );

        final ArgumentCaptor< String > textCaptor = ArgumentCaptor.forClass( String.class );
        verify( pm ).saveText( any(), textCaptor.capture() );
        final String saved = textCaptor.getValue();
        assertTrue( saved.contains( "New Title" ) );   // caller override applied
        assertTrue( saved.contains( "Reference" ) );   // existing field preserved
        assertTrue( saved.contains( "new body" ) );
    }

    @Test
    void saveTextReturnsPageManagerGetPageAfterSaving() throws Exception {
        final PageManager pm = mock( PageManager.class );
        stubSave( pm, "Doc" );
        final Page saved = mock( Page.class );
        when( pm.getPage( "Doc" ) ).thenReturn( saved );

        final Page result = newHelper( pm ).saveText( "Doc", "body", SaveOptions.builder().build() );

        assertNotNull( result );
        assertSame( saved, result );
    }

    // --- attributes written onto the page being saved ------------------------

    private static Page savedPageOf( final PageManager pm ) throws Exception {
        final ArgumentCaptor< Context > ctx = ArgumentCaptor.forClass( Context.class );
        verify( pm ).saveText( ctx.capture(), any() );
        return ctx.getValue().getPage();
    }

    @Test
    void saveTextStampsAuthorMarkupSyntaxAndChangeNoteOntoThePageBeingSaved() throws Exception {
        final PageManager pm = mock( PageManager.class );
        stubPlainSave( pm, "Doc" );

        newHelper( pm ).saveText( "Doc", "body", SaveOptions.builder()
                .author( "alice" ).markupSyntax( "markdown" ).changeNote( "typo" ).build() );

        final Page page = savedPageOf( pm );
        verify( page ).setAuthor( "alice" );
        verify( page ).setAttribute( Page.MARKUP_SYNTAX, "markdown" );
        verify( page ).setAttribute( Page.CHANGENOTE, "typo" );
    }

    @Test
    void saveTextWithNoAttributeOptionsLeavesThePageUntouched() throws Exception {
        final PageManager pm = mock( PageManager.class );
        stubPlainSave( pm, "Doc" );

        newHelper( pm ).saveText( "Doc", "body", SaveOptions.builder().build() );

        final Page page = savedPageOf( pm );
        verify( page, never() ).setAuthor( any() );
        verify( page, never() ).setAttribute( any(), any() );
    }

    @Test
    void eachAttributeOptionIsAppliedIndependently() throws Exception {
        final PageManager pm = mock( PageManager.class );
        stubPlainSave( pm, "Doc" );

        newHelper( pm ).saveText( "Doc", "body", SaveOptions.builder().changeNote( "only a note" ).build() );

        final Page page = savedPageOf( pm );
        verify( page ).setAttribute( Page.CHANGENOTE, "only a note" );
        verify( page, never() ).setAuthor( any() );
        verify( page, never() ).setAttribute( eq( Page.MARKUP_SYNTAX ), any() );
    }

    // --- the guard handed to the page manager ---------------------------------

    private static SaveGuard guardPassedTo( final PageManager pm ) throws Exception {
        final ArgumentCaptor< SaveGuard > guard = ArgumentCaptor.forClass( SaveGuard.class );
        verify( pm ).saveText( any(), any(), guard.capture() );
        return guard.getValue();
    }

    @Test
    void withNoLockingOptionsAndNoExtraGuardThePlainNoneGuardIsUsed() throws Exception {
        final PageManager pm = mock( PageManager.class );
        newHelper( pm ).saveTracked( "Doc", "body", SaveOptions.builder().build() );
        assertSame( SaveGuard.NONE, guardPassedTo( pm ) );
    }

    @Test
    void anExpectedVersionOfZeroOrLessIsNoVersionCheck() throws Exception {
        final PageManager pm = mock( PageManager.class );
        newHelper( pm ).saveTracked( "Doc", "body", SaveOptions.builder().expectedVersion( 0 ).build() );
        assertSame( SaveGuard.NONE, guardPassedTo( pm ) );
    }

    @Test
    void anExpectedVersionOfOneIsChecked() throws Exception {
        final PageManager pm = mock( PageManager.class );
        newHelper( pm ).saveTracked( "Doc", "body", SaveOptions.builder().expectedVersion( 1 ).build() );
        final SaveGuard guard = guardPassedTo( pm );
        final Page current = mock( Page.class );
        when( current.getVersion() ).thenReturn( 2 );
        assertThrows( VersionConflictException.class, () -> guard.check( current, "text" ) );
        when( current.getVersion() ).thenReturn( 1 );
        guard.check( current, "text" );
    }

    @Test
    void aStoredVersionBelowOneIsTreatedAsVersionOne() throws Exception {
        final PageManager pm = mock( PageManager.class );
        newHelper( pm ).saveTracked( "Doc", "body", SaveOptions.builder().expectedVersion( 1 ).build() );
        final SaveGuard guard = guardPassedTo( pm );
        final Page unversioned = mock( Page.class );
        when( unversioned.getVersion() ).thenReturn( -1 );
        guard.check( unversioned, "text" );
    }

    @Test
    void aContentHashAloneIsCheckedAgainstTheStoredText() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final String hash = PageSaveHelper.computeContentHash( "stored" );
        newHelper( pm ).saveTracked( "Doc", "body", SaveOptions.builder().expectedContentHash( hash ).build() );
        final SaveGuard guard = guardPassedTo( pm );
        guard.check( mock( Page.class ), "stored" );
        final VersionConflictException ex = assertThrows( VersionConflictException.class,
                () -> guard.check( mock( Page.class ), "changed" ) );
        assertTrue( ex.isHashConflict() );
    }

    @Test
    void anExtraGuardRunsAfterTheOptionsGuardAndBothMustPass() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final java.util.List< String > order = new java.util.ArrayList<>();
        final SaveGuard extra = ( current, text ) -> order.add( "extra" );
        newHelper( pm ).saveTracked( "Doc", "body", SaveOptions.builder().expectedContentHash(
                PageSaveHelper.computeContentHash( "stored" ) ).build(), extra );
        final SaveGuard guard = guardPassedTo( pm );

        guard.check( mock( Page.class ), "stored" );
        assertEquals( java.util.List.of( "extra" ), order );

        order.clear();
        assertThrows( VersionConflictException.class, () -> guard.check( mock( Page.class ), "changed" ) );
        assertEquals( java.util.List.of(), order, "the extra guard must not run once the options guard has refused" );
    }

    @Test
    void anExtraGuardThatRefusesStopsTheSaveEvenWithNoLockingOptions() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final SaveGuard extra = ( current, text ) -> {
            throw new VersionConflictException( "Doc", 9, 8, false );
        };
        newHelper( pm ).saveTracked( "Doc", "body", SaveOptions.builder().build(), extra );
        final SaveGuard guard = guardPassedTo( pm );
        assertThrows( VersionConflictException.class, () -> guard.check( null, null ) );
    }
}
