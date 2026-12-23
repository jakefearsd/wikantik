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
package com.wikantik.auth.sso;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** How an address with a SAML message is read. Which signatures count is in {@link SamlSignInConversationTest}. */
class SamlRedirectTest {

    /** The order of the parameters in the address does not matter, their spelling does. */
    @Test
    void theSignedPartIsTheTextThatWasSentInTheOrderOfTheBinding() {
        final SamlRedirect read = SamlRedirect.read( "Signature=QUI%3d&SigAlg=a%3ab&client_name=x&RelayState=%2fwiki+a&SAMLRequest=a%2Bb%3D" );
        assertEquals( "a+b=", read.message() );
        assertEquals( "/wiki a", read.relayState() );
        assertEquals( "a:b", read.algorithm() );
        assertArrayEquals( new byte[] { 'A', 'B' }, read.signature() );
        assertTrue( read.isSigned() );
        assertEquals( "SAMLRequest=a%2Bb%3D&RelayState=%2fwiki+a&SigAlg=a%3ab", new String( read.signedPart(), StandardCharsets.UTF_8 ) );
    }

    @Test
    void anUnsignedMessageIsReadToo() {
        final SamlRedirect read = SamlRedirect.read( "SAMLResponse=abc" );
        assertEquals( "abc", read.message() );
        assertNull( read.relayState() );
        assertFalse( read.isSigned() );
        assertThrows( IllegalArgumentException.class, read::algorithm );
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource( strings = {
            "client_name=SAML2Client",
            "SAMLRequest=a&SAMLResponse=b",
            "SAMLResponse=b&SAMLRequest=a",
            "SAMLRequest=a&SAMLRequest=a",
            "SAMLRequest=a&RelayState=1&RelayState=2",
            "SAMLRequest=a&SAMLRequest",
            "%53AMLRequest=a",
            "SAMLRequest=a&Relay%53tate=1",
            "SAMLRequest=a&%53ignature=x",
            "SAMLRequest=a&Sig%41lg=x",
            "SAMLRequest=a&%zz=x"
    } )
    void anAddressThatCanBeReadInTwoWaysOrHoldsNoMessageIsRefused( final String query ) {
        assertThrows( IllegalArgumentException.class, () -> SamlRedirect.read( query ) );
    }
}
