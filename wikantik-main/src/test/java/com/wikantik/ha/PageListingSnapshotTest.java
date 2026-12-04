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
package com.wikantik.ha;

import com.wikantik.api.core.Page;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PageListingSnapshotTest {

    @Test
    void diffFindsChangedAddedDeleted() {
        final PageListingSnapshot before = PageListingSnapshot.of( List.of(
                page( "Kept", 3, 1_000L ), page( "NewVersion", 1, 1_000L ), page( "Touched", 2, 1_000L ),
                page( "Gone", 1, 1_000L ) ) );
        final PageListingSnapshot after = PageListingSnapshot.of( List.of(
                page( "Kept", 3, 1_000L ), page( "NewVersion", 2, 1_000L ), page( "Touched", 2, 2_000L ),
                page( "Fresh", 1, 3_000L ) ) );

        final PageListingSnapshot.Diff diff = before.diff( after );

        assertEquals( Set.of( "NewVersion", "Touched" ), diff.changed() );
        assertEquals( Set.of( "Fresh" ), diff.added() );
        assertEquals( Set.of( "Gone" ), diff.deleted() );
        assertFalse( diff.isEmpty() );
    }

    @Test
    void identicalListingsHaveEmptyDiff() {
        final PageListingSnapshot a = PageListingSnapshot.of( List.of( page( "One", 1, 10L ), page( "Two", 4, 20L ) ) );
        final PageListingSnapshot b = PageListingSnapshot.of( List.of( page( "Two", 4, 20L ), page( "One", 1, 10L ) ) );

        final PageListingSnapshot.Diff diff = a.diff( b );

        assertTrue( diff.isEmpty() );
        assertTrue( diff.changed().isEmpty() && diff.added().isEmpty() && diff.deleted().isEmpty() );
    }

    @Test
    void aPageWithoutALastModifiedDateIsListed() {
        final Page undated = mock( Page.class );
        when( undated.getName() ).thenReturn( "Undated" );
        when( undated.getVersion() ).thenReturn( 1 );
        when( undated.getLastModified() ).thenReturn( null );

        final PageListingSnapshot snapshot = PageListingSnapshot.of( List.of( undated ) );

        assertEquals( new PageListingSnapshot.Entry( 1, 0L ), snapshot.pages().get( "Undated" ) );
    }

    private static Page page( final String name, final int version, final long lastModified ) {
        final Page p = mock( Page.class );
        when( p.getName() ).thenReturn( name );
        when( p.getVersion() ).thenReturn( version );
        when( p.getLastModified() ).thenReturn( new Date( lastModified ) );
        return p;
    }
}
