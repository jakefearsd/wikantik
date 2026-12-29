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
package com.wikantik.knowledge.bundle;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QueryIdentifiersTest {

    @Test
    void findsHyphenatedIdentifiersInOrderUppercasedAndOnce() {
        assertEquals( List.of( "SA-92" ), QueryIdentifiers.in( "SA-92" ) );
        assertEquals( List.of( "SA-91", "ADR-0013" ), QueryIdentifiers.in( "does sa-91 replace ADR-0013, or SA-91?" ) );
        assertEquals( List.of( "CVE-2026-1234" ), QueryIdentifiers.in( "are we hit by CVE-2026-1234." ) );
    }

    @Test
    void keepsAtMostThree() {
        assertEquals( List.of( "SA-1", "SA-2", "SA-3" ), QueryIdentifiers.in( "SA-1 SA-2 SA-3 SA-4" ) );
    }

    @Test
    void ordinaryWordsDatesAndPartsOfLongerNamesAreNotIdentifiers() {
        for ( final String q : List.of( "how is a backup taken", "changes since 2026-12-29", "blue-green deploys",
                "docker1 disk full", "my-SA-92-branch", "SA-92-foo", "SA-92x", "" ) ) {
            assertEquals( List.of(), QueryIdentifiers.in( q ), q );
        }
        assertEquals( List.of(), QueryIdentifiers.in( null ) );
    }

    @Test
    void aSectionIsNamedWhenItsOwnHeadingStartsWithTheWholeIdentifier() {
        assertTrue( QueryIdentifiers.namesSection( "sa-9", List.of( "Log", "SA-9: Title" ) ) );
        assertTrue( QueryIdentifiers.namesSection( "what is SA-9?", List.of( "SA-9" ) ) );
        assertFalse( QueryIdentifiers.namesSection( "SA-9", List.of( "Log", "SA-92: Title" ) ), "a longer identifier" );
        assertFalse( QueryIdentifiers.namesSection( "SA-9", List.of( "SA-9: Title", "Why" ) ), "only a parent heading" );
        assertFalse( QueryIdentifiers.namesSection( "SA-9", List.of( "Replaces SA-9" ) ), "not at the start" );
        assertFalse( QueryIdentifiers.namesSection( "backups", List.of( "SA-9: Title" ) ) );
        assertFalse( QueryIdentifiers.namesSection( "SA-9", List.of() ) );
    }

    @Test
    void findsPageNamesInOrderAndOnce() {
        assertEquals( List.of( "HostDocker2" ), QueryIdentifiers.pageNamesIn( "HostDocker2 ports in use, HostDocker2" ) );
        assertEquals( List.of( "HomeLabFleetAndIngress", "PressroomMcp" ),
            QueryIdentifiers.pageNamesIn( "HomeLabFleetAndIngress: a hostname (see PressroomMcp)." ) );
        assertEquals( List.of( "MLOpsPractices" ), QueryIdentifiers.pageNamesIn( "MLOpsPractices" ) );
        assertEquals( 3, QueryIdentifiers.pageNamesIn( "OneOne TwoTwo ThreeThree FourFour" ).size() );
    }

    @Test
    void ordinaryWordsKeysAndPathsAreNotPageNames() {
        for ( final String q : List.of( "how is a backup taken", "Docker and Caddy", "SA-92", "HTTPS", "camelCase",
                "my-HostDocker2-notes", "HostDocker2_old", "" ) ) {
            assertEquals( List.of(), QueryIdentifiers.pageNamesIn( q ), q );
        }
        assertEquals( List.of(), QueryIdentifiers.pageNamesIn( null ) );
    }

    @Test
    void aPageIsNamedOnlyByItsExactName() {
        assertTrue( QueryIdentifiers.namesPage( "HostDocker2 ports", "HostDocker2" ) );
        assertFalse( QueryIdentifiers.namesPage( "HostDocker2 ports", "HostDocker3" ) );
        assertFalse( QueryIdentifiers.namesPage( "hostdocker2 ports", "HostDocker2" ) );
        assertFalse( QueryIdentifiers.namesPage( "ports", "HostDocker2" ) );
    }

    /** The limit saves lookups; whether a given page is named costs none. */
    @Test
    void aPageIsNamedHoweverManyNamesComeBeforeIt() {
        assertTrue( QueryIdentifiers.namesPage( "move the GitHub JavaScript PostgreSQL job to HostDocker2", "HostDocker2" ) );
    }
}
