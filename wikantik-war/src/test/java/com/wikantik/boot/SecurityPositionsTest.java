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
package com.wikantik.boot;

import com.wikantik.boot.SecurityPositions.Chain;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The inventory is only as good as the unfolding: these are the mistakes in a chain that must not get past it. */
class SecurityPositionsTest {

    private static Chain< String > chain( final String pattern, final String... filters ) {
        return new Chain<>( List.of( pattern ), List.of( filters ) );
    }

    @SafeVarargs
    private static Map< String, List< String > > unfold( final Chain< String >... chains ) {
        return SecurityPositions.unfold( List.of( chains ) );
    }

    @SafeVarargs
    private static String refusal( final Chain< String >... chains ) {
        return assertThrows( IllegalStateException.class, () -> unfold( chains ) ).getMessage();
    }

    @Test
    void listsEachFilterOnceInOrderWithItsWidestPatterns() {
        final Map< String, List< String > > all = unfold( chain( "/api/files/*", "basic", "key", "cookie", "reader" ),
                chain( "/api/*", "basic", "cookie", "reader" ), chain( "/admin/*", "basic", "cookie", "admin", "reader" ),
                chain( "/scim/*", "scim", "reader" ), chain( "/*", "reader" ) );
        assertEquals( List.of( "basic", "key", "cookie", "admin", "scim", "reader" ), new ArrayList<>( all.keySet() ) );
        assertEquals( List.of( "/api/*", "/admin/*" ), all.get( "basic" ) );
        assertEquals( List.of( "/api/files/*" ), all.get( "key" ) );
        assertEquals( List.of( "/admin/*" ), all.get( "admin" ) );
        assertEquals( List.of( "/*" ), all.get( "reader" ) );
    }

    @Test
    void aFilterForgottenInANarrowerChainIsFound() {
        assertTrue( refusal( chain( "/api/files/*", "key" ), chain( "/api/*", "cookie" ) ).contains( "cookie covers [/api/files/*]" ) );
        assertTrue( refusal( chain( "/api/logout", "clear" ), chain( "/*", "policy" ) ).contains( "policy covers [/api/logout]" ) );
    }

    @Test
    void aChainBehindAWiderOneIsFound() {
        assertTrue( refusal( chain( "/*", "reader" ), chain( "/admin/*", "admin", "reader" ) ).contains( "[/admin/*] behind [/*]" ) );
        assertTrue( refusal( chain( "/a/*", "x" ), chain( "/a", "x" ) ).contains( "[/a] behind [/a/*]" ) );
    }

    @Test
    void anotherOrderInOneChainIsFound() {
        assertTrue( refusal( chain( "/a/*", "x", "y" ), chain( "/b/*", "y", "x" ) ).contains( "order" ) );
        assertTrue( refusal( chain( "/a/*", "x", "y" ), chain( "/b/*", "y", "z", "x" ) ).contains( "order" ) );
    }

    /** {@code /apix} is not below {@code /api}. */
    @Test
    void aPrefixEndsAtASlash() {
        assertEquals( Map.of( "x", List.of( "/api/*" ), "y", List.of( "/apix/*" ) ), unfold( chain( "/api/*", "x" ), chain( "/apix/*", "y" ) ) );
    }
}
