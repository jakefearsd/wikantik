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

import com.wikantik.auth.apikeys.ApiKeyService.Scope;
import com.wikantik.auth.apikeys.ApiKeyService.ServiceIdentity;
import com.wikantik.jdbc.testing.IsolatedPostgresDb;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A calling program's record: in a key's place, found by the issuer and subject of its token (ICL-12). */
@RequiresPostgres
class ServiceRecordTest {

    private static final ServiceIdentity ONCALL = new ServiceIdentity( "https://auth.example.com/realms/internal", "sub-1" );

    private ApiKeyService keys;

    @BeforeEach
    void setUp() {
        PostgresTestDb.truncate( "api_keys" );
        keys = new ApiKeyService( PostgresTestDb.createDataSource() );
    }

    private ApiKeyService.Record register() {
        return keys.registerService( ONCALL, "svc-wikantikoncall", "alice", Scope.MCP_AGENT, null, "admin" ).orElseThrow();
    }

    @Test
    void isFoundByIssuerAndSubjectOnly() {
        final ApiKeyService.Record made = register();
        final ApiKeyService.Record found = keys.findService( ONCALL ).orElseThrow();
        assertEquals( made.id(), found.id() );
        assertEquals( new ApiKeyService.Service( ONCALL, null ), found.service() );
        assertEquals( "svc-wikantikoncall", found.label() );
        assertEquals( "alice", found.principalLogin() );
        assertEquals( Scope.MCP_AGENT, found.scope() );
        assertTrue( keys.findService( new ServiceIdentity( ONCALL.issuer(), "sub-2" ) ).isEmpty(), "made again under the same name" );
        assertTrue( keys.findService( new ServiceIdentity( "https://elsewhere.example.com", ONCALL.subject() ) ).isEmpty() );
    }

    @Test
    void noBearerKeyOpensIt() {
        final ApiKeyService.Record made = register();
        assertNull( made.keyHash() );
        for ( final String guess : List.of( "null", ONCALL.subject(), ONCALL.issuer() + " " + ONCALL.subject(), "svc-wikantikoncall" ) ) {
            assertTrue( keys.verify( guess ).isEmpty(), guess );
        }
        assertNull( keys.generate( "alice", "k", Scope.TOOLS, "admin" ).record().service(), "a key is no service" );
    }

    @Test
    void oneActiveRecordForEachCaller() {
        assertTrue( keys.findService( ONCALL ).isEmpty(), "asked before it is made" );
        final ApiKeyService.Record first = register();
        assertTrue( keys.findService( ONCALL ).isPresent(), "the earlier no is not remembered" );
        assertTrue( keys.registerService( ONCALL, "again", "bob", Scope.MCP_READ, null, "admin" ).isEmpty() );

        assertTrue( keys.revoke( first.id(), "admin" ) );
        assertTrue( keys.findService( ONCALL ).isEmpty(), "at once, not after the cache ends" );
        assertEquals( "again", keys.registerService( ONCALL, "again", "bob", Scope.MCP_READ, null, "admin" ).orElseThrow().label() );
        assertEquals( "again", keys.findService( ONCALL ).orElseThrow().label() );
    }

    @Test
    void endsWithItsOwnersAccount() {
        register();
        assertTrue( keys.findService( ONCALL ).isPresent() );
        keys.revokeAllForPrincipal( "alice" );
        assertTrue( keys.findService( ONCALL ).isEmpty() );
    }

    @Test
    void needsANameAnOwnerAndAScopeForReadingPages() {
        assertThrows( IllegalArgumentException.class, () -> keys.registerService( ONCALL, " ", "alice", Scope.MCP_READ, null, "admin" ) );
        assertThrows( IllegalArgumentException.class, () -> keys.registerService( ONCALL, "svc", " ", Scope.MCP_READ, null, "admin" ) );
        assertThrows( IllegalArgumentException.class,
                () -> keys.registerService( new ServiceIdentity( ONCALL.issuer(), " " ), "svc", "alice", Scope.MCP_READ, null, "admin" ) );
        for ( final Scope scope : new Scope[] { Scope.MCP_ADMIN, Scope.ALL, Scope.TOOLS, Scope.ATTEST, Scope.UNKNOWN } ) {
            assertThrows( IllegalArgumentException.class, () -> keys.registerService( ONCALL, "svc", "alice", scope, null, "admin" ), scope.wire() );
        }
    }

    @Test
    void anIdentityTooLongToStoreIsTheCallersMistake() {
        assertThrows( IllegalArgumentException.class, () -> keys.registerService( new ServiceIdentity( "https://auth.example.com", "s".repeat( 256 ) ),
                "svc-x", "alice", Scope.MCP_READ, null, "admin" ) );
        assertThrows( IllegalArgumentException.class, () -> keys.registerService( new ServiceIdentity( "https://auth.example.com", "sub" ),
                "n".repeat( 201 ), "alice", Scope.MCP_READ, null, "admin" ) );
    }

    /** The limit belongs to the record: it is stored, read back, and only a page type is taken. */
    @Test
    void mayBeLimitedToOnePageType() {
        keys.registerService( ONCALL, "svc", "alice", Scope.MCP_READ, "runbook", "admin" ).orElseThrow();
        assertEquals( "runbook", keys.findService( ONCALL ).orElseThrow().service().pageType() );
        assertEquals( "runbook", keys.list().get( 0 ).service().pageType() );
        for ( final String bad : new String[] { "", "Runbook", "unknown", "report" } ) {
            assertThrows( IllegalArgumentException.class, () -> keys.registerService(
                    new ServiceIdentity( ONCALL.issuer(), "sub-9" ), "svc", "alice", Scope.MCP_READ, bad, "admin" ), bad );
        }
    }

    @Test
    void theLogSaysServiceForIt() {
        final Map< String, String > fields = CallerFields.of( register() );
        assertEquals( "service", fields.get( "caller.kind" ) );
        assertEquals( "svc-wikantikoncall", fields.get( "caller.name" ) );
        assertEquals( "alice", fields.get( "caller.owner" ) );
        assertEquals( "agent", CallerFields.of( keys.generate( "alice", "k", Scope.TOOLS, "admin" ).record() ).get( "caller.kind" ) );
    }

    @Test
    void v112KeepsTheKeysAndReapplyIsNoOp() throws Exception {
        try ( IsolatedPostgresDb db = IsolatedPostgresDb.create( 112 );
              Connection c = db.dataSource().getConnection();
              Statement s = c.createStatement() ) {
            s.execute( "INSERT INTO api_keys (key_hash, principal_login, scope) VALUES ('h1', 'alice', 'tools')" );
            final String sql = Files.readString( Path.of( "../bin/db/migrations/V112__api_keys_service_callers.sql" ) );
            s.execute( sql );
            s.execute( sql );
            final ApiKeyService migrated = new ApiKeyService( db.dataSource() );
            assertEquals( 1, migrated.list().size() );
            assertFalse( migrated.list().get( 0 ).isService() );

            assertThrows( SQLException.class, () -> s.execute( "INSERT INTO api_keys (principal_login, scope) VALUES ('a', 'tools')" ),
                    "neither a key nor a caller" );
            assertThrows( SQLException.class, () -> s.execute(
                    "INSERT INTO api_keys (principal_login, scope, token_subject) VALUES ('a', 'tools', 's')" ), "a subject without its issuer" );
            assertThrows( SQLException.class, () -> s.execute(
                    "INSERT INTO api_keys (key_hash, principal_login, scope, token_issuer, token_subject) VALUES ('h2', 'a', 'tools', 'i', 's')" ),
                    "both at once" );
            assertThrows( SQLException.class, () -> s.execute(
                    "INSERT INTO api_keys (key_hash, principal_login, scope, token_page_type) VALUES ('h3', 'a', 'tools', 'runbook')" ),
                    "only a program's record is limited to a page type" );
        }
    }
}
