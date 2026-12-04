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
package com.wikantik.auth;

import com.wikantik.TestJNDIContext;
import com.wikantik.jdbc.guard.GuardedDataSource;
import com.wikantik.jdbc.guard.WriteGuard;
import com.wikantik.jdbc.guard.WriteGuards;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import javax.naming.Context;
import javax.naming.InitialContext;
import javax.naming.NameAlreadyBoundException;
import javax.naming.NamingException;
import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JndiDataSourcesTest {

    private static final String NAME = "jdbc/JndiDataSourcesTest";

    private final DataSource bound = Mockito.mock( DataSource.class );
    private Context env;

    @BeforeEach
    void bind() throws Exception {
        TestJNDIContext.initialize();
        final Context initCtx = new InitialContext();
        try {
            initCtx.bind( "java:comp/env", new TestJNDIContext() );
        } catch( final NameAlreadyBoundException e ) {
            // another test class in this fork already bound it: reuse it
        }
        env = ( Context ) initCtx.lookup( "java:comp/env" );
        env.bind( NAME, bound ); // TestJNDIContext.bind overwrites; its rebind/unbind are no-ops
    }

    @Test
    void lookupIsUnwrappedInSingleMode() throws Exception {
        assertSame( bound, JndiDataSources.lookupOrThrowNaming( NAME ) );
    }

    @Test
    void lookupIsGuardedWhenAGuardIsInstalled() throws Exception {
        final WriteGuard closed = new WriteGuard() {
            @Override public boolean isOpen() { return false; }
            @Override public String describe() { return "closed for test"; }
        };
        try( WriteGuards.Installed ignored = WriteGuards.install( closed ) ) {
            final DataSource ds = JndiDataSources.lookupOrThrowNaming( NAME );
            final GuardedDataSource guarded = assertInstanceOf( GuardedDataSource.class, ds );
            assertSame( bound, guarded.raw() );
            assertSame( bound, assertInstanceOf( GuardedDataSource.class,
                    JndiDataSources.lookup( NAME, "Test", "prop" ) ).raw() );
        }
    }

    @Test
    void missingNameThrowsNamingException() {
        assertThrows( NamingException.class, () -> JndiDataSources.lookupOrThrowNaming( "jdbc/NoSuchThing" ) );
        assertEquals( WriteGuard.OPEN, WriteGuards.current() );
    }
}
