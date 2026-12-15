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
package com.wikantik.api.bundle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class BundleOptionsTest {

    @Test
    void twoArgumentConstructorHasNoPageFilter() {
        final BundleOptions o = new BundleOptions( RetrievalMode.DENSE, 7 );
        assertNull( o.pageFilter() );
        assertEquals( RetrievalMode.DENSE, o.mode() );
        assertEquals( 7, o.maxSections() );
    }

    @Test
    void defaultsHaveNoPageFilter() {
        final BundleOptions d = BundleOptions.defaults();
        assertNull( d.pageFilter() );
        assertNull( d.mode() );
        assertNull( d.maxSections() );
    }

    @Test
    void threeArgumentConstructorCarriesThePredicate() {
        final BundleOptions o = new BundleOptions( null, null, "InScope"::equals );
        assertEquals( true, o.pageFilter().test( "InScope" ) );
        assertEquals( false, o.pageFilter().test( "Other" ) );
    }
}
