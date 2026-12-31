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
package com.wikantik.auth.apikeys;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.wikantik.auth.apikeys.ApiKeyService.Scope;
import org.junit.jupiter.api.Test;

/** The MCP scope hierarchy: MCP_READ ⊂ MCP (admin), with TOOLS/ALL orthogonal. */
class ApiKeyScopeTest {

    @Test
    void mcpFamilyIsHierarchical() {
        // A higher-privilege key satisfies a lower-privilege requirement.
        assertTrue( Scope.MCP_ADMIN.matches( Scope.MCP_READ ) );
        assertTrue( Scope.MCP_ADMIN.matches( Scope.MCP_ADMIN ) );
        assertTrue( Scope.MCP_READ.matches( Scope.MCP_READ ) );
    }

    @Test
    void lowerScopeDoesNotSatisfyHigher() {
        assertFalse( Scope.MCP_READ.matches( Scope.MCP_ADMIN ), "read key must not reach the admin endpoint/tools" );
    }

    @Test
    void theAgentScopeSitsBetweenReadAndAdmin() {
        assertEquals( Scope.MCP_AGENT, Scope.fromWire( "mcp_agent" ) );
        assertTrue( Scope.MCP_AGENT.matches( Scope.MCP_READ ), "an agent key reaches the knowledge endpoint" );
        assertTrue( Scope.MCP_AGENT.matches( Scope.MCP_AGENT ) );
        assertFalse( Scope.MCP_AGENT.matches( Scope.MCP_ADMIN ), "an agent key must not reach the admin endpoint" );
        assertFalse( Scope.MCP_AGENT.matches( Scope.TOOLS ) );
        assertFalse( Scope.MCP_READ.matches( Scope.MCP_AGENT ), "a self-made read key must not see private clusters" );
        assertFalse( Scope.TOOLS.matches( Scope.MCP_AGENT ) );
        assertTrue( Scope.MCP_ADMIN.matches( Scope.MCP_AGENT ) );
        assertTrue( Scope.ALL.matches( Scope.MCP_AGENT ) );
    }

    @Test
    void allCoversEverythingAndToolsIsOrthogonal() {
        for ( final Scope required : Scope.values() ) {
            assertEquals( required != Scope.UNKNOWN && required != Scope.ATTEST, Scope.ALL.matches( required ),
                    "ALL vs " + required );
        }
        // TOOLS (OpenAPI /tools/*) is a separate surface: neither direction crosses into MCP.
        assertTrue( Scope.TOOLS.matches( Scope.TOOLS ) );
        assertFalse( Scope.TOOLS.matches( Scope.MCP_READ ) );
        assertFalse( Scope.MCP_ADMIN.matches( Scope.TOOLS ) );
        assertFalse( Scope.MCP_READ.matches( Scope.TOOLS ) );
    }

    @Test
    void attestStandsAlone() {
        assertEquals( Scope.ATTEST, Scope.fromWire( "attest" ) );
        assertEquals( Scope.ATTEST, Scope.fromStored( "attest" ) );
        assertTrue( Scope.ATTEST.matches( Scope.ATTEST ) );
        assertFalse( Scope.ALL.matches( Scope.ATTEST ), "an 'all' key must not be able to write an approval" );
        for ( final Scope other : Scope.values() ) {
            if ( other != Scope.ATTEST ) {
                assertFalse( other.matches( Scope.ATTEST ), other + " must not satisfy attest" );
                assertFalse( Scope.ATTEST.matches( other ), "attest must not satisfy " + other );
            }
        }
    }

    @Test
    void wireValuesRoundTripAndPreServeLegacyMcp() {
        assertEquals( Scope.MCP_ADMIN, Scope.fromWire( "mcp" ), "legacy 'mcp' keys stay full-admin" );
        assertEquals( Scope.MCP_READ, Scope.fromWire( "mcp_read" ) );
        assertEquals( Scope.TOOLS, Scope.fromWire( "tools" ) );
        assertEquals( Scope.ALL, Scope.fromWire( "all" ) );
        assertEquals( Scope.ALL, Scope.fromWire( null ) );
    }

    @Test
    void adminScopeWireIsMcpAdminAndMcpIsALegacyAlias() {
        assertEquals( "mcp_admin", Scope.MCP_ADMIN.wire() );
        assertEquals( Scope.MCP_ADMIN, Scope.fromWire( "mcp_admin" ) );
        assertTrue( Scope.isLegacyWire( "mcp" ) );
        assertTrue( Scope.isLegacyWire( " MCP " ) );
        assertFalse( Scope.isLegacyWire( "mcp_admin" ) );
        assertFalse( Scope.isLegacyWire( null ) );
        assertEquals( "mcp_read, mcp_agent, mcp_admin, tools, all, attest", Scope.validWireNames(),
                "error messages advertise only the current names" );
    }

    @Test
    void anUnrecognisedNameIsNotAScope() {
        assertThrows( IllegalArgumentException.class, () -> Scope.fromWire( "unknown" ) );
        assertFalse( Scope.validWireNames().contains( "unknown" ) );
        assertEquals( Scope.MCP_ADMIN, Scope.fromWire( "mcp" ) );
        assertTrue( Scope.isLegacyWire( "mcp" ) );
    }

    @Test
    void anUnreadableStoredScopeMatchesNothingNotEvenAllOrItself() {
        for ( final String stored : new String[] { "retired", "RETIRED", "unknown", "", "mcp_admin2" } ) {
            final Scope read = Scope.fromStored( stored );
            assertEquals( Scope.UNKNOWN, read, stored );
            for ( final Scope required : Scope.values() ) {
                assertFalse( read.matches( required ), stored + " must not satisfy " + required );
            }
        }
        assertFalse( Scope.ALL.matches( Scope.UNKNOWN ), "nothing may require UNKNOWN" );
        assertEquals( Scope.UNKNOWN, Scope.fromStored( null ) );
        assertEquals( Scope.ALL, Scope.fromStored( "all" ) );
        assertEquals( Scope.MCP_ADMIN, Scope.fromStored( "mcp" ) );
    }
}
