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

import com.wikantik.api.querylog.ActorType;
import com.wikantik.api.querylog.SourceSurface;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

/** Audit row S13: records and click updates are dropped at submit while the container is not active. */
class JdbcQueryLogServiceActiveOnlyTest {

    private final List< Runnable > submitted = new ArrayList<>();

    private JdbcQueryLogService service( final AtomicBoolean active ) {
        return new JdbcQueryLogService( mock( DataSource.class ), true, submitted::add, active::get );
    }

    @Test
    void doesNothingWhileNotActive() {
        final JdbcQueryLogService svc = service( new AtomicBoolean( false ) );
        svc.log( "q", ActorType.HUMAN, SourceSurface.API_SEARCH, 1 );
        svc.recordClick( "s", "q", 1 );
        assertEquals( 0, submitted.size() );
    }

    @Test
    void runsWhenActive() {
        final AtomicBoolean active = new AtomicBoolean( false );
        final JdbcQueryLogService svc = service( active );
        svc.log( "q", ActorType.HUMAN, SourceSurface.API_SEARCH, 1 );
        active.set( true );
        svc.log( "q", ActorType.HUMAN, SourceSurface.API_SEARCH, 1 );
        svc.recordClick( "s", "q", 1 );
        assertEquals( 2, submitted.size() );
    }
}
