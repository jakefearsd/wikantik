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
package com.wikantik.jdbc.guard;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WriteGuardsTest {

    private static final WriteGuard CLOSED = new WriteGuard() {
        @Override public boolean isOpen() { return false; }
        @Override public String describe() { return "closed"; }
    };

    private static DataSource stub() {
        return ( DataSource ) Proxy.newProxyInstance( DataSource.class.getClassLoader(),
            new Class< ? >[] { DataSource.class }, ( p, m, a ) -> null );
    }

    @Test
    void wrapIsIdentityInSingleMode() {
        final DataSource ds = stub();
        assertSame( WriteGuard.OPEN, WriteGuards.current() );
        assertSame( ds, WriteGuards.wrap( ds ) );
    }

    @Test
    void wrapIsIdempotent() {
        final DataSource ds = stub();
        try ( var ignored = WriteGuards.install( CLOSED ) ) {
            final DataSource once = WriteGuards.wrap( ds );
            assertTrue( once instanceof GuardedDataSource );
            assertNotSame( ds, once );
            assertSame( once, WriteGuards.wrap( once ) );
            assertSame( ds, ( ( GuardedDataSource ) once ).raw() );
        }
    }

    @Test
    void installRestoresPrevious() {
        try ( var outer = WriteGuards.install( CLOSED ) ) {
            assertSame( CLOSED, WriteGuards.current() );
            try ( var inner = WriteGuards.install( WriteGuard.OPEN ) ) {
                assertSame( WriteGuard.OPEN, WriteGuards.current() );
            }
            assertSame( CLOSED, WriteGuards.current() );
        }
        assertSame( WriteGuard.OPEN, WriteGuards.current() );
    }
}
