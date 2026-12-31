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
package com.wikantik.attestation;

import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.SqlBinder;
import com.wikantik.jdbc.testing.MigrationApplier;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** V110: the two attestation tables as the migration leaves them, and what the application's role may do. */
@RequiresPostgres
class PageAttestationSchemaTest {

    private static final String PROBE = "attestation_probe";
    private static final String PAGE = "01ATTESTSCHEMA000000000001";

    private final Jdbc jdbc = new Jdbc( PostgresTestDb.createDataSource() );

    @BeforeEach
    void setUp() {
        PostgresTestDb.truncate( "page_attestations", "page_body_state" );
    }

    /**
     * A plain login role that holds only what V110 grants. It starts with UPDATE on the records, as the
     * migrate role's default privileges give the application's role on every new table
     * (bin/db/create-migrate-user.sh), so the migration has to take it back.
     */
    private PGSimpleDataSource appRole() throws SQLException {
        jdbc.execute( "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '" + PROBE + "') THEN "
                + "CREATE ROLE " + PROBE + " LOGIN PASSWORD '" + PROBE + "' NOSUPERUSER; END IF; END $$" );
        jdbc.execute( "GRANT UPDATE ON page_attestations TO " + PROBE );
        applyV110( PROBE );
        final PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl( PostgresTestDb.getJdbcUrl() );
        ds.setUser( PROBE );
        ds.setPassword( PROBE );
        return ds;
    }

    private void applyV110( final String role ) throws SQLException {
        final Path file = MigrationApplier.findRepoRoot().resolve( "bin/db/migrations/V110__page_attestations.sql" );
        try ( Connection conn = PostgresTestDb.createDataSource().getConnection() ) {
            MigrationApplier.applyFile( conn, file, role );
        }
    }

    private List< String > strings( final String sql ) throws SQLException {
        return jdbc.query( sql, SqlBinder.NONE, rs -> rs.getString( 1 ) );
    }

    private List< String > shape() throws SQLException {
        return strings( "SELECT table_name || '.' || column_name || ' ' || data_type || ' ' || is_nullable "
                + "|| ' ' || COALESCE(column_default, '') FROM information_schema.columns "
                + "WHERE table_name IN ('page_attestations', 'page_body_state') "
                + "UNION ALL SELECT indexdef FROM pg_indexes "
                + "WHERE tablename IN ('page_attestations', 'page_body_state') "
                + "UNION ALL SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid::regclass::text "
                + "IN ('page_attestations', 'page_body_state') "
                + "UNION ALL SELECT sequencename FROM pg_sequences WHERE sequencename LIKE 'page\\_%' "
                + "UNION ALL SELECT grantee || ' ' || table_name || ' ' || privilege_type "
                + "FROM information_schema.role_table_grants "
                + "WHERE table_name IN ('page_attestations', 'page_body_state') ORDER BY 1" );
    }

    @Test
    void reapplyingTheMigrationChangesNothing() throws SQLException {
        final List< String > before = shape();
        assertTrue( before.contains( "page_body_state_seq" ), before.toString() );
        applyV110( PostgresTestDb.getUsername() );
        applyV110( PostgresTestDb.getUsername() );
        assertEquals( before, shape() );
    }

    @Test
    void noColumnHoldsPageText() throws SQLException {
        assertEquals( Set.of( "id", "kind", "canonical_id", "slug", "version", "body_hash", "withdraws", "by_name",
                        "by_ref", "note", "acted_at", "recorded_at", "source_product", "source_item", "source_url",
                        "key_owner", "idempotency_key", "request_hash" ),
                Set.copyOf( strings( "SELECT column_name FROM information_schema.columns "
                        + "WHERE table_name = 'page_attestations'" ) ) );
    }

    @Test
    void theApplicationRoleCannotChangeARecord() throws SQLException {
        final Jdbc app = new Jdbc( appRole() );
        insertRecord( app );

        final SQLException refused = assertThrows( SQLException.class,
                () -> app.update( "UPDATE page_attestations SET note = 'changed'", SqlBinder.NONE ) );
        assertEquals( "42501", refused.getSQLState(), refused.getMessage() );

        assertEquals( 1, app.update( "DELETE FROM page_attestations", SqlBinder.NONE ) );
    }

    @Test
    void theApplicationRoleCanTakeASequenceValueAndWriteTheBodyState() throws SQLException {
        final Jdbc app = new Jdbc( appRole() );
        app.update( "INSERT INTO page_body_state (canonical_id, seq, slug, changed_at) "
                + "VALUES ('" + PAGE + "', nextval('page_body_state_seq'), 'P', NOW())", SqlBinder.NONE );
        assertEquals( 1, app.update( "UPDATE page_body_state SET seq = nextval('page_body_state_seq')",
                SqlBinder.NONE ) );
    }

    @Test
    void deletingThePageLeavesBothRows() throws SQLException {
        jdbc.update( "INSERT INTO page_canonical_ids (canonical_id, current_slug, title, type) "
                + "VALUES ('" + PAGE + "', 'AttestSchemaProbe', 'Probe', 'article')", SqlBinder.NONE );
        insertRecord( jdbc );
        jdbc.update( "INSERT INTO page_body_state (canonical_id, seq, slug, changed_at) "
                + "VALUES ('" + PAGE + "', nextval('page_body_state_seq'), 'P', NOW())", SqlBinder.NONE );

        assertEquals( 1, jdbc.update( "DELETE FROM page_canonical_ids WHERE canonical_id = '" + PAGE + "'",
                SqlBinder.NONE ) );

        assertEquals( List.of( "1" ), strings( "SELECT COUNT(*) FROM page_attestations" ) );
        assertEquals( List.of( "1" ), strings( "SELECT COUNT(*) FROM page_body_state" ) );
    }

    private static void insertRecord( final Jdbc with ) throws SQLException {
        with.update( "INSERT INTO page_attestations (kind, canonical_id, slug, by_name, acted_at, source_product, "
                + "key_owner, idempotency_key, request_hash) VALUES ('approved', '" + PAGE + "', 'P', 'Dana', NOW(), "
                + "'wikantikwork', 'owner', 'k', repeat('a', 64))", SqlBinder.NONE );
    }
}
