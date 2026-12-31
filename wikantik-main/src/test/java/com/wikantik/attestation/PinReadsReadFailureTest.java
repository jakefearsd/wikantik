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

import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A page that cannot be read is a failed call, never an answer: "missing" or "stale" from a disk error would tell a
 * caller that a design was deleted or changed.
 */
@RequiresPostgres
class PinReadsReadFailureTest {

    private static final String SLUG = "FlakyPage";

    private String cid;
    private PageManager pages;
    private PinReads reads;

    @BeforeEach
    void setUp() throws Exception {
        AttestationFixture.truncate();
        cid = AttestationFixture.newCanonicalId();
        final PageBodyStateRepository rows = new PageBodyStateRepository( PostgresTestDb.createDataSource() );
        rows.write( cid, SLUG, 1, "v1:recorded", false );
        final Page page = Mockito.mock( Page.class );
        Mockito.when( page.getName() ).thenReturn( SLUG );
        Mockito.when( page.getVersion() ).thenReturn( 1 );
        pages = Mockito.mock( PageManager.class );
        Mockito.when( pages.pageExists( SLUG ) ).thenReturn( true );
        Mockito.when( pages.getPage( SLUG, PageProvider.LATEST_VERSION ) ).thenReturn( page );
        Mockito.when( pages.getPageInfo( SLUG, PageProvider.LATEST_VERSION ) ).thenReturn( page );
        // What the page manager's forgiving reads give when the store fails.
        Mockito.when( pages.getPureText( SLUG, 1 ) ).thenReturn( "" );
        Mockito.when( pages.getPageText( SLUG, 1 ) ).thenThrow( new ProviderException( "the disk is away" ) );
        reads = new PinReads( new AttestationStore( rows,
                new PageAttestationRepository( PostgresTestDb.createDataSource() ) ), pages );
    }

    @Test
    void describingAPageThatCannotBeReadFails() {
        assertThrows( IllegalStateException.class, () -> reads.describe( cid ) );
    }

    @Test
    void checkingAPinOnAPageThatCannotBeReadFails() {
        assertThrows( IllegalStateException.class,
                () -> reads.check( List.of( new PinReads.Pin( "r1", cid, null, "v1:recorded" ) ) ) );
    }
}
