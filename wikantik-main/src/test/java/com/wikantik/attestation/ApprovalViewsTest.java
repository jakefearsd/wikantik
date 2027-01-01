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
package com.wikantik.attestation;

import com.wikantik.api.managers.PageManager;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@RequiresPostgres
class ApprovalViewsTest {

    private static final String APPROVED = "Intro.\n\n### OLD-01: Cents\n\nOne.\n\n### OLD-02: Review\n\nTwo.\n";
    private static final String CHANGED = "Intro.\n\n### OLD-01: Cents\n\nOne.\n\n### OLD-02: Review\n\nOther.\n"
            + "\n### OLD-03: New\n\nThree.\n";

    private final DataSource ds = PostgresTestDb.createDataSource();
    private final PageBodyStateRepository bodies = new PageBodyStateRepository( ds );
    private final PageManager pages = mock( PageManager.class );
    private final ApprovalViews views =
            new ApprovalViews( new AttestationStore( bodies, new PageAttestationRepository( ds ) ), pages );

    @BeforeEach
    void truncate() {
        AttestationFixture.truncate();
    }

    /** A page whose current text is `current`, approved at version 1 when it read `approved`. */
    private String page( final String slug, final String approved, final String current ) throws Exception {
        final String id = AttestationFixture.newCanonicalId();
        bodies.write( id, slug, 2, BodyHashes.bodyHash( current ), false );
        AttestationFixture.approve( id, slug, 1, BodyHashes.bodyHash( approved ) );
        when( pages.pageExists( slug, 1 ) ).thenReturn( true );
        when( pages.getPageText( slug, 1 ) ).thenReturn( approved );
        when( pages.getPageText( slug, PageProvider.LATEST_VERSION ) ).thenReturn( current );
        return id;
    }

    @Test
    void anApprovedPageShowsStateVersionAndDateAndPeopleOnlyWhenAsked() throws Exception {
        final String id = page( "A", APPROVED, APPROVED );

        assertEquals( Map.of( "state", "approved", "version", 1, "at", AttestationFixture.ACTED_AT.toString() ),
                views.withChanges( List.of( id ), false ).get( id ) );
        assertEquals( Map.of( "state", "approved", "version", 1, "at", AttestationFixture.ACTED_AT.toString(),
                        "by", AttestationFixture.APPROVER, "item", AttestationFixture.SOURCE_ITEM ),
                views.withChanges( List.of( id ), true ).get( id ) );
        assertEquals( views.withChanges( List.of( id ), true ).get( id ), views.forSlug( "A", true ).orElseThrow() );
    }

    @Test
    void theAnswerToASaveGivesNoStateWhenTheRecordedHashIsNotThatOfTheStoredText() throws Exception {
        // The hash is recorded after the save. When that did not happen, the row still describes the old text, and
        // the state worked out from it would call a changed text approved.
        page( "Stale", APPROVED, APPROVED );
        final String stored = AttestationFixture.page( "01STALE", CHANGED );

        final SaveApproval answer = SaveApproval.of( views, "Stale", stored );

        assertNull( answer.approval(), String.valueOf( answer.approval() ) );
    }

    @Test
    void theAnswerToASaveGivesTheStateOfTheStoredTextWithThePeople() throws Exception {
        page( "Fresh", APPROVED, CHANGED );

        final SaveApproval answer = SaveApproval.of( views, "Fresh", CHANGED );

        assertEquals( "changed_since_approval", answer.approval().get( "state" ) );
        assertEquals( List.of( "OLD-02", "OLD-03" ), answer.approval().get( "changed" ) );
        assertEquals( AttestationFixture.APPROVER, answer.approval().get( "by" ) );
    }

    @Test
    void theAnswerToASaveWarnsOfApprovalFieldsEvenWhenItCannotGiveTheState() throws Exception {
        page( "StaleField", APPROVED, APPROVED );
        final String stored = "---\napproved_version: 3\n---\n\n" + CHANGED;

        final SaveApproval answer = SaveApproval.of( views, "StaleField", stored );

        assertNull( answer.approval() );
        assertEquals( List.of( "approved_version" ), answer.warnings().stream().map( w -> w.field() ).toList() );
    }

    @Test
    void aChangedPageNamesTheRequirementsOnlyWhereAsked() throws Exception {
        final String id = page( "B", APPROVED, CHANGED );

        final Map< String, Object > full = views.withChanges( List.of( id ), false ).get( id );
        assertEquals( "changed_since_approval", full.get( "state" ) );
        assertEquals( List.of( "OLD-02", "OLD-03" ), full.get( "changed" ) );
        assertFalse( views.summaries( List.of( id ), false ).get( id ).containsKey( "changed" ) );
    }

    @Test
    void withoutTheApprovedTextNoRequirementIsListed() throws Exception {
        final String id = page( "C", APPROVED, CHANGED );
        when( pages.getPageText( "C", 1 ) ).thenReturn( "something else" );

        final Map< String, Object > full = views.withChanges( List.of( id ), false ).get( id );
        assertEquals( "changed_since_approval", full.get( "state" ) );
        assertFalse( full.containsKey( "changed" ) );
    }

    @Test
    void aPageWithoutARecordHasNothingAndAWithdrawnOneIsADraft() throws Exception {
        final String none = AttestationFixture.newCanonicalId();
        bodies.write( none, "D", 1, "v1:x", false );
        final String id = AttestationFixture.newCanonicalId();
        bodies.write( id, "E", 1, "v1:test", false );
        AttestationFixture.withdraw( AttestationFixture.approve( id, "E", 1 ), id, "E" );

        final Map< String, Map< String, Object > > all = views.summaries( List.of( none, id ), true );
        assertEquals( Map.of( id, Map.of( "state", "draft" ) ), all );
        assertTrue( views.forSlug( "D", true ).isEmpty() );
    }

    @Test
    void aListOfPagesTakesOneQueryForTheRecordsAndOneForTheRows() throws Exception {
        final List< String > ids = new ArrayList<>();
        for ( int i = 0; i < 25; i++ ) {
            ids.add( page( "P" + i, APPROVED, APPROVED ) );
        }
        final AtomicInteger statements = new AtomicInteger();
        final DataSource counted = counting( ds, statements );

        final Map< String, Map< String, Object > > all = new ApprovalViews( new AttestationStore(
                new PageBodyStateRepository( counted ), new PageAttestationRepository( counted ) ), pages )
                .summaries( ids, false );

        assertEquals( 25, all.size() );
        assertEquals( 2, statements.get() );
    }

    @Test
    void aReadThatFailsLeavesTheApprovalOut() throws Exception {
        final DataSource broken = mock( DataSource.class );
        when( broken.getConnection() ).thenThrow( new SQLException( "down" ) );
        final ApprovalViews failing = new ApprovalViews( new AttestationStore(
                new PageBodyStateRepository( broken ), new PageAttestationRepository( broken ) ), pages );

        assertTrue( failing.summaries( List.of( AttestationFixture.newCanonicalId() ), true ).isEmpty() );
        assertTrue( failing.forSlug( "A", true ).isEmpty() );
    }

    @Test
    void noIdsMeanNoRead() {
        final DataSource untouched = mock( DataSource.class );

        assertTrue( new ApprovalViews( new AttestationStore( new PageBodyStateRepository( untouched ),
                new PageAttestationRepository( untouched ) ), pages ).summaries( List.of(), true ).isEmpty() );
        verifyNoInteractions( untouched );
    }

    @Test
    void pagesAskedForByNameTakeOneReadAndNameChangesOnlyWhereTheTextGoes() throws Exception {
        page( "F", APPROVED, CHANGED );
        page( "G", APPROVED, CHANGED );
        final AtomicInteger statements = new AtomicInteger();
        final DataSource counted = counting( ds, statements );
        final ApprovalViews once = new ApprovalViews( new AttestationStore(
                new PageBodyStateRepository( counted ), new PageAttestationRepository( counted ) ), pages );

        final Map< String, Map< String, Object > > all = once.bySlug( List.of( "F", "G", "Nowhere" ), Set.of( "F" ), false );

        assertEquals( Set.of( "F", "G" ), all.keySet() );
        assertEquals( List.of( "OLD-02", "OLD-03" ), all.get( "F" ).get( "changed" ) );
        assertEquals( "changed_since_approval", all.get( "G" ).get( "state" ) );
        assertFalse( all.get( "G" ).containsKey( "changed" ) );
        assertFalse( all.get( "F" ).containsKey( "by" ) );
        assertEquals( 2, statements.get() );
    }

    @Test
    void namesThatAreNotThereMeanNoReadOfRecords() {
        final DataSource untouched = mock( DataSource.class );

        assertTrue( new ApprovalViews( new AttestationStore( new PageBodyStateRepository( untouched ),
                new PageAttestationRepository( untouched ) ), pages ).bySlug( List.of(), Set.of(), true ).isEmpty() );
        verifyNoInteractions( untouched );
    }

    private static DataSource counting( final DataSource real, final AtomicInteger statements ) {
        return proxy( DataSource.class, real, ( name, result ) -> result instanceof Connection connection
                ? proxy( Connection.class, connection, ( called, statement ) -> {
                    if ( called.startsWith( "prepare" ) || "createStatement".equals( called ) ) {
                        statements.incrementAndGet();
                    }
                    return statement;
                } )
                : result );
    }

    private interface After {
        Object apply( String method, Object result );
    }

    private static < T > T proxy( final Class< T > type, final T real, final After after ) {
        return type.cast( Proxy.newProxyInstance( type.getClassLoader(), new Class< ?>[] { type }, ( p, method, args ) -> {
            try {
                return after.apply( method.getName(), method.invoke( real, args ) );
            } catch ( final InvocationTargetException e ) {
                throw e.getCause();
            }
        } ) );
    }
}
