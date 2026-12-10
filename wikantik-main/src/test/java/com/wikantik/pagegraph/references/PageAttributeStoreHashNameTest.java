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
package com.wikantik.pagegraph.references;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Pins the on-disk cache file name: upper-case MD5 hex of the page name plus {@code .cache}. */
class PageAttributeStoreHashNameTest {

    private final PageAttributeStore store = new PageAttributeStore( () -> "unused" );

    @Test
    void fileNameIsUpperCaseMd5HexOfTheUtf8PageName() {
        assertEquals( "A02C83A7DBD96295BEAEFB72C2BEE2DE.cache", store.hashFileName( "Main" ) );
        assertEquals( "D41D8CD98F00B204E9800998ECF8427E.cache", store.hashFileName( "" ) );
    }

    @Test
    void nullNameHasNoFile() {
        assertNull( store.hashFileName( null ) );
    }
}
