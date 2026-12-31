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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** V110 and V111: the two attestation tables as the migrations leave them, and what the application's role may do. */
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
        try ( Connection conn = PostgresTestDb.createDataSource().getConnection() ) {
            applyTo( conn, role );
        }
    }

    /** V110 and every later migration of the records table, in order. */
    private static void applyTo( final Connection conn, final String role ) throws SQLException {
        for ( final Path file : attestationMigrations() ) {
            MigrationApplier.applyFile( conn, file, role );
        }
    }

    private static List< Path > attestationMigrations() {
        final Path dir = MigrationApplier.findRepoRoot().resolve( "bin/db/migrations" );
        return MigrationApplier.listMigrations( dir ).stream()
                .filter( file -> MigrationApplier.versionNumber( file ) >= 110
                        && file.getFileName().toString().contains( "page_attestations" ) )
                .toList();
    }

    /**
     * One role that owns the tables and runs the wiki, as on a workstation or a small installation without a
     * separate migrate role. The foreign-key check of {@code withdraws} runs as the table's owner and locks the
     * record it points at, which needs UPDATE: with UPDATE taken from that one role, no withdrawal could be
     * written ("permission denied for table page_attestations"). A database of its own, because the shared
     * one belongs to a superuser, whom no privilege stops.
     */
    @Test
    void aRoleThatOwnsTheTablesCanRecordAWithdrawalAndStillCannotChangeARecord() throws SQLException, IOException {
        final String database = "attestation_owner_probe";
        jdbc.execute( "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '" + PROBE + "') THEN "
                + "CREATE ROLE " + PROBE + " LOGIN PASSWORD '" + PROBE + "' NOSUPERUSER; END IF; END $$" );
        jdbc.execute( "DROP DATABASE IF EXISTS " + database );
        jdbc.execute( "CREATE DATABASE " + database + " OWNER " + PROBE );
        try {
            final PGSimpleDataSource ds = new PGSimpleDataSource();
            ds.setUrl( PostgresTestDb.getJdbcUrl().replaceFirst( "(jdbc:postgresql://[^/]+/)[^?]+", "$1" + database ) );
            ds.setUser( PROBE );
            ds.setPassword( PROBE );
            final Jdbc owner = new Jdbc( ds );
            // The migrations' own text, run by the role itself (so it owns what they create); the database has
            // no bookkeeping table, so the files are not applied through MigrationApplier.
            for ( final Path file : attestationMigrations() ) {
                owner.execute( MigrationApplier.substituteAppUser( Files.readString( file ), PROBE ) );
            }
            insertRecord( owner );
            final String id = owner.query( "SELECT id FROM page_attestations", SqlBinder.NONE,
                    rs -> rs.getString( 1 ) ).get( 0 );

            assertEquals( 1, owner.update( "INSERT INTO page_attestations (kind, canonical_id, slug, withdraws, "
                    + "by_name, acted_at, source_product, key_owner, idempotency_key, request_hash) VALUES ("
                    + "'withdrawn', '" + PAGE + "', 'P', " + id + ", 'Dana', NOW(), 'wikantikwork', 'owner', 'k2', "
                    + "repeat('b', 64))", SqlBinder.NONE ), "the withdrawal is written" );

            final SQLException refused = assertThrows( SQLException.class,
                    () -> owner.update( "UPDATE page_attestations SET note = 'changed'", SqlBinder.NONE ) );
            assertEquals( "42501", refused.getSQLState(), refused.getMessage() );
        } finally {
            jdbc.execute( "DROP DATABASE IF EXISTS " + database + " WITH (FORCE)" );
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
                + "WHERE table_name IN ('page_attestations', 'page_body_state') "
                + "UNION ALL SELECT 'trigger ' || tgname FROM pg_trigger WHERE NOT tgisinternal "
                + "AND tgrelid = 'page_attestations'::regclass ORDER BY 1" );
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
