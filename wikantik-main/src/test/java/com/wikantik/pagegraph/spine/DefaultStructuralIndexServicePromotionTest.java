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
package com.wikantik.pagegraph.spine;

import com.wikantik.api.core.Page;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.pagegraph.Confidence;
import com.wikantik.api.pagegraph.PageDescriptor;
import com.wikantik.api.pagegraph.Verification;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Promotion's structural step ({@code structural-index-persist}, write guard open). A standby built its projection
 * without writing the canonical-id and verification rows; when the promotion's final catch-up has vouched that the
 * projection reflects the page store, the step writes those rows from it, exactly as a rebuild would (the same
 * descriptors, the verification recomputed now), without re-parsing the corpus. Without a vouch, or once anything
 * changed the projection after it, the step rebuilds in full as before.
 */
@SuppressWarnings( { "unchecked", "rawtypes" } )
class DefaultStructuralIndexServicePromotionTest {

    private static final String ID_A = "01PROMOTIONPERSIST00000000A";
    private static final String ID_B = "01PROMOTIONPERSIST00000000B";
    private static final String ID_FLAKY = "01PROMOTIONPERSIST0000000FL";

    private PageManager pageManager;
    private PageCanonicalIdsDao dao;
    private PageVerificationDao verificationDao;
    private DefaultStructuralIndexService svc;
    private final AtomicBoolean mayPersist = new AtomicBoolean( false );
    private final List< Page > store = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        pageManager = mock( PageManager.class );
        dao = mock( PageCanonicalIdsDao.class );
        when( dao.upsert( anyString(), anyString(), anyString(), anyString(), any() ) )
                .thenReturn( PageCanonicalIdsDao.UpsertResult.WRITTEN );
        verificationDao = mock( PageVerificationDao.class );
        when( verificationDao.findAll() ).thenReturn( Map.of() );
        svc = new DefaultStructuralIndexService( pageManager, dao, verificationDao, null, new StructuralIndexMetrics() );
        svc.setPersistAllowed( mayPersist::get );
        when( pageManager.getAllPages() ).thenAnswer( inv -> ( Collection ) List.copyOf( store ) );
        page( "PageA", ID_A, "Title A", "alice" );
        page( "PageB", ID_B, "Title B", "bob" );
        page( "Unclaimed", null, "No id", null );
    }

    @Test
    void aVouchedProjectionIsPersistedWithoutReParsingThePages() throws Exception {
        svc.rebuild();                                   // the standby's rebuild: in memory only
        assertTrue( svc.vouchProjection() );
        clearInvocations( pageManager );
        mayPersist.set( true );                          // the guard opened

        svc.persistOrRebuild();

        verify( pageManager, never() ).getPureText( any() );
        verify( pageManager, never() ).getAllPages();
        verify( dao ).upsert( ID_A, "PageA", "Title A", "article", null );
        verify( dao ).upsert( ID_B, "PageB", "Title B", "article", null );
        verify( dao, times( 2 ) ).upsert( anyString(), anyString(), anyString(), anyString(), any() );
        final ArgumentCaptor< Verification > row = ArgumentCaptor.forClass( Verification.class );
        verify( verificationDao ).upsert( eq( ID_A ), row.capture() );
        assertEquals( "alice", row.getValue().verifiedBy() );
        verify( verificationDao ).upsert( eq( ID_B ), any() );
        assertTrue( svc.getByCanonicalId( ID_A ).isPresent() );
    }

    @Test
    void thePersistedVerificationIsRecomputedAsARebuildWould() {
        svc.rebuild();
        svc.vouchProjection();
        mayPersist.set( true );
        svc.persistOrRebuild();
        final ArgumentCaptor< Verification > fromVouch = ArgumentCaptor.forClass( Verification.class );
        verify( verificationDao ).upsert( eq( ID_A ), fromVouch.capture() );

        clearInvocations( verificationDao );
        svc.rebuild();                                   // what promotion did before
        final ArgumentCaptor< Verification > fromRebuild = ArgumentCaptor.forClass( Verification.class );
        verify( verificationDao ).upsert( eq( ID_A ), fromRebuild.capture() );

        assertEquals( fromRebuild.getValue(), fromVouch.getValue() );
        assertEquals( Confidence.STALE, fromVouch.getValue().confidence(), "verified in 2020: stale by now" );
    }

    @Test
    void withoutAVouchTheDeferredPersistRebuildsInFull() throws Exception {
        svc.rebuild();
        clearInvocations( pageManager );
        mayPersist.set( true );

        svc.persistOrRebuild();

        verify( pageManager ).getAllPages();
        verify( dao, times( 2 ) ).upsert( anyString(), anyString(), anyString(), anyString(), any() );
    }

    @Test
    void aChangeToTheProjectionAfterTheVouchForcesAFullRebuild() throws Exception {
        svc.rebuild();
        svc.vouchProjection();
        svc.onPageSaved( "PageA" );                      // anything that moves the projection voids the vouch
        clearInvocations( pageManager );
        mayPersist.set( true );

        svc.persistOrRebuild();

        verify( pageManager ).getAllPages();
    }

    @Test
    void aVouchIsUsedOnce() throws Exception {
        svc.rebuild();
        svc.vouchProjection();
        mayPersist.set( true );
        svc.persistOrRebuild();
        clearInvocations( pageManager );

        svc.persistOrRebuild();

        verify( pageManager ).getAllPages();
    }

    @Test
    void anIndexWhoseLastRebuildFailedCannotBeVouchedFor() throws Exception {
        svc.rebuild();
        when( pageManager.getAllPages() ).thenThrow( new com.wikantik.api.exceptions.ProviderException( "down" ) );
        svc.rebuild();                                   // DEGRADED: the projection is not known to be complete
        svc.refreshPage( "PageA" );                      // an in-place update does not make it complete again

        assertFalse( svc.vouchProjection() );
    }

    // ---- a rebuild that could not read every page is not complete (review I1) -----------------------------------
    // Before, promotion's own full rebuild re-read such a page and repaired it; a vouch would skip that re-read.

    @Test
    void aRebuildThatFailedToIndexAPageCannotBeVouchedFor() {
        final Page broken = unreadable( "Broken" );
        when( pageManager.getPureText( broken ) ).thenThrow( new IllegalStateException( "volume hiccup" ) );

        svc.rebuild();

        assertFalse( svc.vouchProjection(), "a page the rebuild failed to index is not in the projection" );
    }

    @Test
    void aRebuildThatReadAPageAsEmptyBecauseTheReadFailedCannotBeVouchedFor() throws Exception {
        // getPureText turns a ProviderException into "": only the throwing read tells it from an empty page.
        final Page broken = unreadable( "Broken" );
        when( pageManager.getPureText( broken ) ).thenReturn( "" );
        when( pageManager.getPageText( eq( "Broken" ), anyInt() ) )
                .thenThrow( new com.wikantik.api.exceptions.ProviderException( "volume hiccup" ) );

        svc.rebuild();

        assertFalse( svc.vouchProjection(), "the page was indexed blank, not as it is" );
    }

    @Test
    void aGenuinelyEmptyPageDoesNotStopTheVouch() throws Exception {
        final Page empty = unreadable( "Empty" );
        when( pageManager.getPureText( empty ) ).thenReturn( "" );
        when( pageManager.getPageText( eq( "Empty" ), anyInt() ) ).thenReturn( "" );

        svc.rebuild();

        assertTrue( svc.vouchProjection() );
    }

    @Test
    void aCleanRebuildAfterOneThatFailedAPageCanBeVouchedForAgain() {
        final Page broken = unreadable( "Broken" );
        when( pageManager.getPureText( broken ) ).thenThrow( new IllegalStateException( "volume hiccup" ) );
        svc.rebuild();
        store.remove( broken );

        svc.rebuild();

        assertTrue( svc.vouchProjection() );
    }

    @Test
    void aChangedPageReadAsEmptyBecauseTheReadFailedIsNotRefreshed() throws Exception {
        svc.rebuild();
        final Page pageA = pageManager.getPage( "PageA" );
        when( pageManager.getPureText( pageA ) ).thenReturn( "" );
        when( pageManager.getPageText( eq( "PageA" ), anyInt() ) )
                .thenThrow( new com.wikantik.api.exceptions.ProviderException( "volume hiccup" ) );

        assertFalse( svc.refreshPage( "PageA" ), "the in-place refresh must not vouch for a page it could not read" );
    }

    @Test
    void aChangedPageWhoseLookupThrowsIsNotRefreshed() {
        svc.rebuild();
        when( pageManager.getPage( "PageA" ) ).thenThrow( new IllegalStateException( "volume hiccup" ) );

        assertFalse( svc.refreshPage( "PageA" ) );
    }

    @Test
    void aPageWhoseTextComesBackAsNothingCountsAsUnread() {
        final Page gone = unreadable( "Gone" );
        when( pageManager.getPureText( gone ) ).thenReturn( "" );   // getPageText answers null: the read found nothing

        svc.rebuild();

        assertFalse( svc.vouchProjection() );
    }

    // ---- an empty first read that a second read contradicts (re-review N1) ----------------------------------------
    // The first read failed behind "" and the retry got the page: the page is indexed from the retry's text, so the
    // projection holds it as it is, and nothing is left unread.

    @Test
    void aRebuildIndexesAPageFromTheSecondReadWhenTheFirstCameBackEmpty() throws Exception {
        final Page flaky = unreadable( "Flaky" );
        when( pageManager.getPureText( flaky ) ).thenReturn( "" );
        when( pageManager.getPageText( eq( "Flaky" ), anyInt() ) ).thenReturn( text( ID_FLAKY, "Flaky title", "flaky" ) );

        svc.rebuild();

        assertEquals( "Flaky title", svc.getByCanonicalId( ID_FLAKY ).map( PageDescriptor::title ).orElse( null ),
                "the page is indexed from the read that worked, not blank" );
        assertTrue( svc.vouchProjection(), "and the projection holds it as it is" );
    }

    @Test
    void aRefreshIndexesAPageFromTheSecondReadWhenTheFirstCameBackEmpty() throws Exception {
        svc.rebuild();
        final Page pageA = pageManager.getPage( "PageA" );
        when( pageManager.getPureText( pageA ) ).thenReturn( "" );
        when( pageManager.getPageText( eq( "PageA" ), anyInt() ) ).thenReturn( text( ID_A, "Title A, edited", "flaky" ) );

        assertTrue( svc.refreshPage( "PageA" ) );

        assertEquals( "Title A, edited", svc.getByCanonicalId( ID_A ).map( PageDescriptor::title ).orElse( null ),
                "the in-place refresh indexed the read that worked, not a blank page" );
    }

    @Test
    void aSaveIndexesAPageFromTheSecondReadWhenTheFirstCameBackEmpty() throws Exception {
        svc.rebuild();
        final Page pageA = pageManager.getPage( "PageA" );
        when( pageManager.getPureText( pageA ) ).thenReturn( "" );
        when( pageManager.getPageText( eq( "PageA" ), anyInt() ) ).thenReturn( text( ID_A, "Title A, saved", "flaky" ) );

        svc.onPageSaved( "PageA" );

        assertEquals( "Title A, saved", svc.getByCanonicalId( ID_A ).map( PageDescriptor::title ).orElse( null ) );
    }

    @Test
    void anIndexNeverRebuiltCannotBeVouchedFor() {
        assertFalse( svc.vouchProjection() );
    }

    @Test
    void pagesReindexedAndDroppedInPlaceArePersistedAsARebuildWould() throws Exception {
        svc.rebuild();
        page( "PageA", ID_A, "Title A, edited", "alice" );
        store.removeIf( p -> p.getName().equals( "PageB" ) );
        page( "PageC", "01PROMOTIONPERSIST00000000C", "Title C", "carol" );

        assertTrue( svc.refreshPage( "PageA" ) );
        assertTrue( svc.refreshPage( "PageC" ) );
        assertTrue( svc.dropPage( "PageB" ) );
        assertTrue( svc.vouchProjection() );
        mayPersist.set( true );
        svc.persistOrRebuild();

        verify( dao ).upsert( ID_A, "PageA", "Title A, edited", "article", null );
        verify( dao ).upsert( "01PROMOTIONPERSIST00000000C", "PageC", "Title C", "article", null );
        verify( dao, never() ).upsert( eq( ID_B ), anyString(), anyString(), anyString(), any() );
        verify( dao, never() ).delete( anyString() );    // the active container retired B's row when it deleted B
        assertTrue( svc.getByCanonicalId( ID_B ).isEmpty() );
        assertTrue( svc.resolveSlugFromCanonicalId( "01PROMOTIONPERSIST00000000C" ).isPresent() );
    }

    @Test
    void droppingAPageWritesNothingWhileNotAllowed() {
        svc.rebuild();
        store.removeIf( p -> p.getName().equals( "PageB" ) );

        assertTrue( svc.dropPage( "PageB" ) );

        verify( dao, never() ).delete( anyString() );
        verify( verificationDao, never() ).deleteByCanonicalId( anyString() );
        assertTrue( svc.getByCanonicalId( ID_B ).isEmpty() );
        assertTrue( svc.dropPage( "NeverIndexed" ), "a page the index never had is already dropped" );
    }

    @Test
    void aPageThatCannotBeReadIsNotRefreshed() {
        svc.rebuild();

        assertFalse( svc.refreshPage( "Missing" ) );
    }

    @Test
    void aPageThatLostItsIdIsNotPersistedUnderTheOldOne() throws Exception {
        svc.rebuild();
        page( "PageA", null, "Title A", null );
        svc.refreshPage( "PageA" );
        svc.vouchProjection();
        mayPersist.set( true );

        svc.persistOrRebuild();

        verify( dao, never() ).upsert( eq( ID_A ), anyString(), anyString(), anyString(), any() );
        verify( dao, times( 1 ) ).upsert( anyString(), anyString(), anyString(), anyString(), any() );
    }

    /** A page text with the given frontmatter; the body ends in "body of " for the caller to complete. */
    private static String text( final String id, final String title, final String verifiedBy ) {
        final StringBuilder fm = new StringBuilder( "---\n" );
        if ( id != null ) fm.append( "canonical_id: " ).append( id ).append( '\n' );
        fm.append( "title: " ).append( title ).append( "\ntype: article\n" );
        if ( verifiedBy != null ) {
            fm.append( "verified_at: 2020-01-01T00:00:00Z\nverified_by: " ).append( verifiedBy ).append( '\n' );
        }
        return fm.append( "---\nbody of " ).toString();
    }

    /** Adds a page to the store whose text the caller stubs. */
    private Page unreadable( final String name ) {
        final Page p = mock( Page.class );
        when( p.getName() ).thenReturn( name );
        when( p.getLastModified() ).thenReturn( new java.util.Date( 1700000000000L ) );
        when( pageManager.getPage( name ) ).thenReturn( p );
        store.add( p );
        return p;
    }

    /** Puts (or replaces) a page in the store; {@code id} null leaves it without an authored canonical_id. */
    private void page( final String name, final String id, final String title, final String verifiedBy ) {
        store.removeIf( p -> p.getName().equals( name ) );
        final Page p = mock( Page.class );
        when( p.getName() ).thenReturn( name );
        when( p.getLastModified() ).thenReturn( new java.util.Date( 1700000000000L ) );
        when( pageManager.getPureText( p ) ).thenReturn( text( id, title, verifiedBy ) + name );
        when( pageManager.getPage( name ) ).thenReturn( p );
        store.add( p );
    }
}
