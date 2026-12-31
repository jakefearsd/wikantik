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
package com.wikantik.mcp.tools;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.TestEngine;
import com.wikantik.api.managers.PageManager;
import com.wikantik.attestation.AttestationFixture;
import com.wikantik.jdbc.testing.RequiresPostgres;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** {@code delete_pages} on an attested page (DPA-25): refused for that page, the rest of the batch goes on. */
@RequiresPostgres
class AttestedDeletePagesToolTest {

    private static final String PAGE = "AttestedMcpPage";
    private static final String OTHER = "AttestedMcpOther";

    private TestEngine engine;

    @AfterEach
    void tearDown() {
        AttestationFixture.truncate();
        engine.deleteQuietly( PAGE, OTHER );
        engine.stop();
    }

    @Test
    void theAttestedPageIsReportedAndTheOtherIsDeleted() throws Exception {
        AttestationFixture.truncate();
        final String cid = AttestationFixture.newCanonicalId();
        engine = AttestationFixture.start( true );
        engine.saveText( PAGE, AttestationFixture.page( cid, "Approved." ) );
        engine.saveText( OTHER, "Nothing attests this one." );
        AttestationFixture.approve( cid, PAGE, 1 );
        final PageManager pages = engine.getManager( PageManager.class );

        final McpSchema.CallToolResult result = new DeletePagesTool( pages, null, null )
                .execute( Map.of( "slugs", List.of( PAGE, OTHER ), "confirm", true ) );

        final JsonObject payload = JsonParser.parseString(
                ( ( McpSchema.TextContent ) result.content().get( 0 ) ).text() ).getAsJsonObject();
        final JsonObject first = payload.getAsJsonArray( "results" ).get( 0 ).getAsJsonObject();
        assertFalse( first.get( "deleted" ).getAsBoolean(), payload.toString() );
        assertEquals( "attested", first.get( "reason" ).getAsString(), payload.toString() );
        final String error = first.get( "error" ).getAsString();
        for ( final String part : new String[] { AttestationFixture.APPROVER, AttestationFixture.ACTED_AT.toString(),
                "version 1", AttestationFixture.SOURCE_ITEM, "administrator", "release" } ) {
            assertTrue( error.contains( part ), "'" + part + "' is missing from: " + error );
        }
        assertTrue( payload.getAsJsonArray( "results" ).get( 1 ).getAsJsonObject().get( "deleted" ).getAsBoolean() );
        assertTrue( pages.pageExists( PAGE ) );
        assertFalse( pages.pageExists( OTHER ) );
    }
}
