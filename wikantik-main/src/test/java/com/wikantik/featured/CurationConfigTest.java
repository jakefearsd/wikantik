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
package com.wikantik.featured;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CurationConfigTest {

    @Test
    void defaultsAreCuratedThenEngagementWithAnEmptyList() {
        final CurationConfig c = CurationConfig.defaults();
        assertEquals( "curated_then_engagement", c.source() );
        assertTrue( c.curated().isEmpty() );
        assertEquals( new EngagementSettings( 28, "reading", 3 ), c.engagement() );
    }

    @Test
    void engagementBoundsAreEnforced() {
        assertThrows( IllegalArgumentException.class, () -> new EngagementSettings( 0, "reading", 3 ) );
        assertThrows( IllegalArgumentException.class, () -> new EngagementSettings( 91, "reading", 3 ) );
        assertThrows( IllegalArgumentException.class, () -> new EngagementSettings( 28, "reading", -1 ) );
        assertThrows( IllegalArgumentException.class, () -> new EngagementSettings( 28, "clicks", 3 ) );
        assertEquals( 90, new EngagementSettings( 90, "visitors", 0 ).days() );
    }

    @Test
    void anUnknownSourceIsRefused() {
        assertThrows( IllegalArgumentException.class,
            () -> new CurationConfig( "random", List.of(), EngagementSettings.defaults(), null, null ) );
    }
}
