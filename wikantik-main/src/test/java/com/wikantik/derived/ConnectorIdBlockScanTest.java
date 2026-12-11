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
package com.wikantik.derived;

import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A mistyped properties key with no connector id must be ignored, not abort connector wiring at startup. */
class ConnectorIdBlockScanTest {

    @Test
    void keyMissingItsIdIsSkippedNotFatal() {
        final Properties p = new Properties();
        // Operator forgot the id: "<prefix>seeds" ends with ".seeds" only by sharing the prefix's final dot.
        p.setProperty( "wikantik.connectors.webcrawler.seeds", "https://example.com/" );
        p.setProperty( "wikantik.connectors.webcrawler.good.seeds", "https://example.org/" );

        final var found = assertDoesNotThrow( () -> ConnectorWiringHelper.webcrawlerConfigs( p ) );

        assertEquals( 1, found.size() );
        assertTrue( found.containsKey( "good" ) );
    }

    @Test
    void scanIdBlocksSkipsAKeyWhoseMarkerOverlapsThePrefix() {
        final Properties p = new Properties();
        p.setProperty( "wikantik.connectors.feed.feed_urls", "x" );
        assertTrue( assertDoesNotThrow( () ->
                ConnectorWiringHelper.scanIdBlocks( p, "wikantik.connectors.feed.", ".feed_urls",
                        ( id, idPrefix ) -> Optional.of( id ) ) ).isEmpty() );
    }
}
