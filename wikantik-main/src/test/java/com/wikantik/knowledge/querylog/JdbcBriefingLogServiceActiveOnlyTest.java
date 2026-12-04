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
package com.wikantik.knowledge.querylog;

import com.wikantik.api.briefing.BriefingLogEntry;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

/** Audit row S14: a briefing-log entry is dropped at submit while the container is not active. */
class JdbcBriefingLogServiceActiveOnlyTest {

    private static final BriefingLogEntry ENTRY = new BriefingLogEntry( "", "", false, 1, 1, 1, 0, 0, "mcp", 0, 0, "x" );

    private final List< Runnable > submitted = new ArrayList<>();

    @Test
    void doesNothingWhileNotActive() {
        new JdbcBriefingLogService( mock( DataSource.class ), true, submitted::add, () -> false ).log( ENTRY );
        assertEquals( 0, submitted.size() );
    }

    @Test
    void runsWhenActive() {
        final AtomicBoolean active = new AtomicBoolean( false );
        final JdbcBriefingLogService svc = new JdbcBriefingLogService( mock( DataSource.class ), true, submitted::add, active::get );
        svc.log( ENTRY );
        active.set( true );
        svc.log( ENTRY );
        assertEquals( 1, submitted.size() );
    }
}
