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

import com.wikantik.jdbc.testing.FaultInjectingDataSource;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** A record and its page's new place in the change list are written together or not at all. */
@RequiresPostgres
class PageAttestationRepositoryRollbackTest {

    private static final String PAGE = "01ATTESTROLL00000000000001";

    @BeforeEach
    void setUp() {
        PostgresTestDb.truncate( "page_attestations", "page_body_state" );
    }

    @Test
    void aFailedSeqBumpLeavesNoRecord() {
        final PageBodyStateRepository states = new PageBodyStateRepository( PostgresTestDb.createDataSource() );
        states.write( PAGE, "Design", 9, "v1:b21c", false );
        final PageBodyState before = states.find( PAGE ).orElseThrow();
        final FaultInjectingDataSource faulty = new FaultInjectingDataSource( PostgresTestDb.createDataSource() );
        // 1 = the record INSERT, 2 = the sequence lock, 3 = the page_body_state upsert.
        faulty.failOn( 3, new AssertionError( "boom" ) );

        assertThrows( AssertionError.class, () -> new PageAttestationRepository( faulty )
                .record( PageAttestationRepositoryTest.approval( PAGE, "k1", "a".repeat( 64 ) ) ) );

        assertEquals( 1, faulty.rollbacks() );
        assertEquals( 0, faulty.commits() );
        assertEquals( List.of(), new PageAttestationRepository( PostgresTestDb.createDataSource() ).listForPage( PAGE ) );
        assertEquals( before, states.find( PAGE ).orElseThrow() );
    }

    /** A release writes several records: all of them or none. */
    @Test
    void aFailureInALaterRecordOfOneWriteLeavesNoRecordAtAll() {
        final PageBodyStateRepository states = new PageBodyStateRepository( PostgresTestDb.createDataSource() );
        states.write( PAGE, "Design", 9, "v1:b21c", false );
        final PageBodyState before = states.find( PAGE ).orElseThrow();
        final FaultInjectingDataSource faulty = new FaultInjectingDataSource( PostgresTestDb.createDataSource() );
        // The first record takes statements 1 to 4 (insert, lock, upsert, read back); 5 is the second insert.
        faulty.failOn( 5, new AssertionError( "boom" ) );

        assertThrows( AssertionError.class, () -> new PageAttestationRepository( faulty ).recordAll( List.of(
                PageAttestationRepositoryTest.approval( PAGE, "k1", "a".repeat( 64 ) ),
                PageAttestationRepositoryTest.approval( PAGE, "k2", "b".repeat( 64 ) ) ) ) );

        assertEquals( 1, faulty.rollbacks() );
        assertEquals( 0, faulty.commits() );
        assertEquals( List.of(), new PageAttestationRepository( PostgresTestDb.createDataSource() ).listForPage( PAGE ) );
        assertEquals( before, states.find( PAGE ).orElseThrow() );
    }
}
