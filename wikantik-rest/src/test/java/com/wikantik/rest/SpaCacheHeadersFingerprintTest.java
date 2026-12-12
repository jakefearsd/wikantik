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
package com.wikantik.rest;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import com.wikantik.featured.FeaturedSelection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SpaCacheHeadersFingerprintTest {

    @Test
    void fingerprintIsTheFirstSixSha256BytesInLowerHex() throws Exception {
        assertEquals( "ba7816bf8f01", SpaCacheHeaders.fingerprintOf( "abc".getBytes( StandardCharsets.UTF_8 ) ) );
        assertEquals( "e3b0c44298fc", SpaCacheHeaders.fingerprintOf( new byte[ 0 ] ) );
    }

    private static FeaturedSelection selectionWith( final String fp ) {
        final FeaturedSelection s = mock( FeaturedSelection.class );
        when( s.fingerprint() ).thenReturn( fp );
        return s;
    }

    private static String etag( final String text, final FeaturedSelection sel ) {
        return SpaCacheHeaders.etagFor( "shell" + SpaCacheHeaders.featuredFingerprint( text, sel ), 3, 1000L, true, false );
    }

    @Test
    void featuredPagesFoldsTheSelectionFingerprintIntoTheEtag() {
        final String text = "# Home\n[{FeaturedPages max=5}]";
        assertNotEquals( etag( text, selectionWith( "aaaa1111" ) ), etag( text, selectionWith( "bbbb2222" ) ) );
    }

    @Test
    void aPageWithoutThePluginIsUnaffected() {
        final String text = "# Home\nplain";
        assertEquals( etag( text, selectionWith( "aaaa1111" ) ), etag( text, selectionWith( "bbbb2222" ) ) );
        assertEquals( "", SpaCacheHeaders.featuredFingerprint( "[{FeaturedPages}]", null ) );
    }

    @Test
    void aFailingSelectionAppendsNothing() {
        final FeaturedSelection s = mock( FeaturedSelection.class );
        when( s.fingerprint() ).thenThrow( new IllegalStateException( "boom" ) );
        assertEquals( "", SpaCacheHeaders.featuredFingerprint( "[{FeaturedPages}]", s ) );
    }
}
