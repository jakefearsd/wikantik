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
package com.wikantik.jdbc;

import com.wikantik.jdbc.testing.IsolatedPostgresDb;
import com.wikantik.jdbc.testing.MigrationApplier;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V104 drops the removed work management feature's database objects and tightens the {@code api_keys}
 * scope constraint. Runs in a database of its own (the shared test schema is never altered): every
 * migration below V104 is applied, then V104.
 */
@RequiresPostgres
class DropWorkManagementMigrationTest {

    private static final String V104 = "V104__drop_work_management.sql";

    private IsolatedPostgresDb db;

    /** A directory holding only V104, so it can be applied (and re-applied) on its own. */
    @TempDir
    Path v104Dir;

    @BeforeEach
    void migrateToV103() throws Exception {
        db = IsolatedPostgresDb.create( 104 );
        java.nio.file.Files.copy( MigrationApplier.findRepoRoot().resolve( "bin/db/migrations" ).resolve( V104 ),
            v104Dir.resolve( V104 ) );
    }

    @AfterEach
    void drop() throws Exception {
        db.close();
    }

    private void applyV104() throws SQLException {
        MigrationApplier.applyAll( db.dataSource(), "test", v104Dir );
    }

    private List< String > query( final String sql ) throws SQLException {
        final List< String > out = new ArrayList<>();
        try ( Connection c = db.dataSource().getConnection(); Statement st = c.createStatement();
              ResultSet rs = st.executeQuery( sql ) ) {
            while ( rs.next() ) {
                out.add( rs.getString( 1 ) );
            }
        }
        return out;
    }

    private void exec( final String sql ) throws SQLException {
        try ( Connection c = db.dataSource().getConnection(); Statement st = c.createStatement() ) {
            st.execute( sql );
        }
    }

    private void insertWorkItem() throws SQLException {
        exec( "INSERT INTO work_project (key, name) VALUES ('AB', 'Alpha')" );
        exec( "INSERT INTO work_item (project_id, seq, level, kind, title, rank, reporter)"
            + " SELECT id, 1, 'task', 'software', 'a task', 1.0, 'alice' FROM work_project WHERE key = 'AB'" );
    }

    private void insertKey( final String scope ) throws SQLException {
        exec( "INSERT INTO api_keys (key_hash, principal_login, label, scope, created_at, created_by)"
            + " VALUES ('h-" + scope + "', 'alice', 'l', '" + scope + "', now(), 'admin')" );
    }

    private List< String > tables() throws SQLException {
        return query( "SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace"
            + " WHERE n.nspname = 'public' AND c.relkind IN ('r','p') ORDER BY 1" );
    }

    /** Every relation (any kind), type, function and constraint in the public schema whose name starts with work_. */
    private List< String > workLeftovers() throws SQLException {
        return query(
              "SELECT 'rel ' || c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace"
            + "   WHERE n.nspname = 'public' AND c.relname LIKE 'work\\_%'"
            + " UNION ALL SELECT 'type ' || t.typname FROM pg_type t JOIN pg_namespace n ON n.oid = t.typnamespace"
            + "   WHERE n.nspname = 'public' AND t.typname LIKE 'work\\_%'"
            + " UNION ALL SELECT 'proc ' || p.proname FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace"
            + "   WHERE n.nspname = 'public' AND p.proname LIKE 'work\\_%'"
            + " UNION ALL SELECT 'constraint ' || conname FROM pg_constraint WHERE conname LIKE 'work\\_%'"
            + " UNION ALL SELECT 'trigger ' || tgname FROM pg_trigger WHERE NOT tgisinternal AND tgname LIKE 'work\\_%'" );
    }

    /** Everything the schema holds that a second application could change. */
    private List< String > schemaFingerprint() throws SQLException {
        return query(
              "SELECT 'rel ' || c.relkind::text || ' ' || c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace"
            + "   WHERE n.nspname = 'public'"
            + " UNION ALL SELECT 'con ' || conrelid::regclass || ' ' || conname || ' ' || pg_get_constraintdef( oid )"
            + "   FROM pg_constraint WHERE connamespace = 'public'::regnamespace"
            + " UNION ALL SELECT 'col ' || table_name || '.' || column_name FROM information_schema.columns"
            + "   WHERE table_schema = 'public'"
            + " ORDER BY 1" );
    }

    @Test
    void leavesNothingNamedWorkBehind() throws Exception {
        insertWorkItem();
        assertTrue( tables().contains( "work_item" ), "precondition: the feature's tables exist before V104" );
        assertTrue( workLeftovers().size() > 30, "precondition" );

        applyV104();

        assertEquals( List.of(), workLeftovers() );
        assertEquals( List.of(), query( "SELECT relname FROM pg_class WHERE relname LIKE 'work\\_%'"
            + " OR relname LIKE 'idx\\_work\\_%'" ) );
    }

    @Test
    void theApiKeyScopeConstraintNoLongerAdmitsWorkAndKeepsTheOthers() throws Exception {
        applyV104();

        for ( final String ok : new String[] { "mcp", "mcp_admin", "mcp_read", "tools", "all" } ) {
            insertKey( ok );
        }
        final SQLException refused = assertThrows( SQLException.class, () -> insertKey( "work" ) );
        assertTrue( refused.getMessage().contains( "api_keys_scope_chk" ), refused.getMessage() );
        assertEquals( 5, query( "SELECT key_hash FROM api_keys" ).size() );
    }

    @Test
    void applyingItASecondTimeSucceedsAndChangesNothing() throws Exception {
        applyV104();
        final List< String > after = schemaFingerprint();

        applyV104();

        assertEquals( after, schemaFingerprint() );
    }

    @Test
    void aSurvivingWorkScopedKeyMakesTheWholeMigrationFailAndLeavesTheSchemaAsItWas() throws Exception {
        insertWorkItem();
        insertKey( "work" );
        final List< String > before = schemaFingerprint();

        final SQLException failed = assertThrows( SQLException.class, this::applyV104 );

        assertTrue( failed.getMessage().contains( "api_keys_scope_chk" ), failed.getMessage() );
        assertTrue( tables().contains( "work_item" ), "the feature's tables are still there" );
        assertEquals( List.of( "1" ), query( "SELECT count(*)::text FROM work_item" ), "and so is its data" );
        assertEquals( before, schemaFingerprint() );
    }

    @Test
    @Timeout( value = 60, unit = java.util.concurrent.TimeUnit.SECONDS )
    void behindAHeldLockOnApiKeysItGivesUpAfterAboutTenSecondsAndChangesNothing() throws Exception {
        insertWorkItem();
        final List< String > before = schemaFingerprint();

        // A long reader (a pg_dump, say) holds api_keys; ADD CONSTRAINT needs ACCESS EXCLUSIVE and must not queue behind it.
        try ( Connection holder = db.dataSource().getConnection() ) {
            holder.setAutoCommit( false );
            try ( Statement st = holder.createStatement() ) {
                st.execute( "LOCK TABLE api_keys IN ACCESS SHARE MODE" );
            }
            final long start = System.nanoTime();
            final SQLException refused = assertThrows( SQLException.class, this::applyV104 );
            final long seconds = java.util.concurrent.TimeUnit.NANOSECONDS.toSeconds( System.nanoTime() - start );

            assertTrue( refused.getMessage().contains( "lock timeout" ), refused.getMessage() );
            assertTrue( seconds >= 9 && seconds < 30, "gave up after " + seconds + " s" );
            holder.rollback();
        }
        assertEquals( before, schemaFingerprint(), "the failed attempt left the schema as it was" );
    }

    @Test
    void everyLivingTableSurvives() throws Exception {
        final List< String > before = tables();
        final List< String > living = new ArrayList<>( new TreeSet<>( before ) );
        living.removeIf( t -> t.startsWith( "work_" ) );
        assertTrue( living.contains( "api_keys" ) && living.contains( "agent_report" ) && living.size() > 20,
            "precondition: the living tables were found: " + living );

        applyV104();

        assertEquals( living, tables() );
    }
}
