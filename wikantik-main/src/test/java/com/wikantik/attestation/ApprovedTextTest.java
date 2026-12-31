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

import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.managers.PageManager;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ApprovedTextTest {

    private static final String SLUG = "Design";
    private static final String TEXT = "The text.";

    private final PageManager pages = mock( PageManager.class );

    private static PageAttestation approval( final Integer version, final String hash ) {
        return new PageAttestation( 1, Instant.EPOCH, new NewAttestation( AttestationKind.APPROVED, "ID", SLUG, version,
                hash, null, "Jane Doe", null, null, Instant.EPOCH, "wikantikwork", "X-1", null, "owner", "key", "0" ) );
    }

    @Test
    void foundTextComesWithItsVersion() throws Exception {
        when( pages.pageExists( SLUG, 3 ) ).thenReturn( true );
        when( pages.getPageText( SLUG, 3 ) ).thenReturn( TEXT );

        final ApprovedText read = ApprovedText.read( pages, SLUG, approval( 3, BodyHashes.bodyHash( TEXT ) ) );

        assertNull( read.reason() );
        assertEquals( TEXT, read.text() );
        assertEquals( 3, read.version() );
    }

    @Test
    void noApprovalIsNotApproved() throws Exception {
        assertEquals( ApprovedText.Reason.NOT_APPROVED, ApprovedText.read( pages, SLUG, null ).reason() );
    }

    @Test
    void noVersionMissingVersionAndAnotherHashAreUnavailable() throws Exception {
        when( pages.pageExists( SLUG, 3 ) ).thenReturn( true );
        when( pages.getPageText( SLUG, 3 ) ).thenReturn( TEXT );

        for ( final PageAttestation record : new PageAttestation[] { approval( null, "v1:x" ),
                approval( 4, BodyHashes.bodyHash( TEXT ) ), approval( 3, "v1:x" ) } ) {
            final ApprovedText read = ApprovedText.read( pages, SLUG, record );
            assertEquals( ApprovedText.Reason.UNAVAILABLE, read.reason() );
            assertNull( read.text() );
        }
    }

    @Test
    void aReadFailureIsNotAnAnswer() throws Exception {
        when( pages.pageExists( SLUG, 3 ) ).thenThrow( new ProviderException( "disk" ) );

        assertThrows( ProviderException.class, () -> ApprovedText.read( pages, SLUG, approval( 3, "v1:x" ) ) );
    }
}
