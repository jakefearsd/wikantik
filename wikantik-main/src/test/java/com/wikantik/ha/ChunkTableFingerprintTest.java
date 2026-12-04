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
package com.wikantik.ha;

import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@RequiresPostgres
class ChunkTableFingerprintTest {

    private DataSource ds;

    @BeforeEach
    void setUp() {
        ds = PostgresTestDb.createDataSource();
        PostgresTestDb.truncate( "content_chunk_embeddings", "kg_content_chunks" );
    }

    @Test
    void changesOnInsertAndOnDelete() throws SQLException {
        final ChunkTableFingerprint fingerprint = new ChunkTableFingerprint( ds );
        final Optional< String > empty = fingerprint.read();
        assertTrue( empty.isPresent(), "an empty table still has a fingerprint" );

        insertChunk( "FingerprintPage", 0 );
        insertChunk( "FingerprintPage", 1 );
        final Optional< String > afterInsert = fingerprint.read();
        assertTrue( afterInsert.isPresent() );
        assertNotEquals( empty, afterInsert, "an insert must change the fingerprint" );

        Jdbc.unguarded( ds ).update( "DELETE FROM kg_content_chunks WHERE chunk_index = 1", ps -> { } );
        final Optional< String > afterDelete = fingerprint.read();
        assertTrue( afterDelete.isPresent() );
        assertNotEquals( afterInsert, afterDelete, "a delete must change the fingerprint" );

        Jdbc.unguarded( ds ).update( "INSERT INTO content_chunk_embeddings (chunk_id, model_code, dim, vec) "
                + "SELECT id, 'test-model', 1, '\\x00000000'::bytea FROM kg_content_chunks", ps -> { } );
        assertNotEquals( afterDelete, fingerprint.read(), "an embedding write must change the fingerprint" );
    }

    @Test
    void aFailedReadIsEmpty() throws SQLException {
        final DataSource broken = mock( DataSource.class );
        when( broken.getConnection() ).thenThrow( new SQLException( "database is down" ) );

        assertTrue( new ChunkTableFingerprint( broken ).read().isEmpty() );
    }

    private void insertChunk( final String page, final int index ) throws SQLException {
        Jdbc.unguarded( ds ).update( "INSERT INTO kg_content_chunks (page_name, chunk_index, text, char_count, "
                + "token_count_estimate, content_hash) VALUES (?, ?, 'some chunk text', 15, 4, 'hash')", ps -> {
                    ps.setString( 1, page );
                    ps.setInt( 2, index );
                } );
    }
}
