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
package com.wikantik.auth;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a log line may say about a browser session: enough to tell two apart, nothing a reader of the log could use. */
class SessionTagTest {

    @Test
    void theTagTellsSessionsApartAndNeverHoldsTheId() {
        final String id = "4F2A9C0D1E3B5A7788990011AABBCCDD";
        final String tag = SessionTag.of( new MockHttpSession( null, id ) );
        assertTrue( tag.matches( "[0-9a-f]{8}" ), tag );
        assertTrue( !id.toLowerCase( java.util.Locale.ROOT ).contains( tag ), tag );
        assertEquals( tag, SessionTag.of( new MockHttpSession( null, id ) ), "the same in every line" );
        assertEquals( tag, SessionTag.ofId( id ) );
        assertNotEquals( tag, SessionTag.of( new MockHttpSession( null, id + "0" ) ) );
    }

    @Test
    void noSessionHasNoTag() {
        assertEquals( "(none)", SessionTag.of( null ) );
        assertEquals( "(none)", SessionTag.ofId( null ) );
    }
}
