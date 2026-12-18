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

import com.wikantik.jdbc.testing.IsolatedPostgresDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A stored key whose scope text this build does not know (the retired {@code work}) is refused on every surface. */
@RequiresPostgres
class UnknownStoredScopeAccessTest {

    private static final String TOKEN = ApiKeyService.TOKEN_PREFIX + "retired-work-scope";

    private IsolatedPostgresDb db;
    private ApiKeyService service;

    /** A database of its own, with the scope constraint dropped: the shared schema no longer admits {@code work}. */
    @BeforeEach
    void setUp() throws Exception {
        db = IsolatedPostgresDb.create();
        final DataSource ds = db.dataSource();
        try ( Connection c = ds.getConnection(); java.sql.Statement st = c.createStatement() ) {
            st.execute( "ALTER TABLE api_keys DROP CONSTRAINT api_keys_scope_chk" );
        }
        try ( Connection c = ds.getConnection();
              PreparedStatement ps = c.prepareStatement(
                      "INSERT INTO api_keys (key_hash, principal_login, label, scope, created_at, created_by)"
                      + " VALUES (?, 'alice', 'old', 'work', now(), 'admin')" ) ) {
            ps.setString( 1, ApiKeyService.sha256Hex( TOKEN ) );
            ps.executeUpdate();
        }
        service = new ApiKeyService( ds );
    }

    @AfterEach
    void dropDatabase() throws Exception {
        db.close();
    }

    private static final class Filter extends AbstractApiAccessFilter {
        Filter( final ApiKeyService svc, final ApiKeyService.Scope required ) {
            super( new Surface( "Test", "test.access", required,
                    Outcome.Denied.of( HttpServletResponse.SC_SERVICE_UNAVAILABLE, "{\"error\":\"unconfigured\"}" ),
                    "{\"error\":\"Key not authorized for Test\"}" ), null, false, s -> true, svc );
        }
    }

    @Test
    void theKeyGetsTheWrongScopeRefusalWhateverScopeASurfaceRequires() {
        for ( final ApiKeyService.Scope required : ApiKeyService.Scope.values() ) {
            final HttpServletRequest req = mock( HttpServletRequest.class );
            when( req.getHeader( "Authorization" ) ).thenReturn( "Bearer " + TOKEN );
            when( req.getRemoteAddr() ).thenReturn( "10.0.0.1" );

            final var denied = assertInstanceOf( AbstractApiAccessFilter.Outcome.Denied.class,
                    new Filter( service, required ).authorize( req ), "surface requiring " + required );

            assertEquals( HttpServletResponse.SC_FORBIDDEN, denied.status(), "surface requiring " + required );
            assertEquals( "{\"error\":\"Key not authorized for Test\"}", denied.body() );
        }
    }
}
