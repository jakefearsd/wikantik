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
package com.wikantik.search.embedding;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLTimeoutException;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.intThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * B6: the centroid query carries a timeout, so a refresh blocked on a lock wait or a half-open socket ends in an
 * exception (logged, the previous snapshot kept, retried) instead of holding the single refresh slot for ever.
 */
class PageCentroidLoaderTimeoutTest {

    @Test
    void theCentroidQueryHasATimeoutAndATimedOutLoadFailsClosed() throws Exception {
        final PreparedStatement ps = mock( PreparedStatement.class );
        when( ps.executeQuery() ).thenThrow( new SQLTimeoutException( "canceling statement due to statement timeout" ) );
        final Connection conn = mock( Connection.class );
        when( conn.prepareStatement( anyString() ) ).thenReturn( ps );
        when( conn.getAutoCommit() ).thenReturn( true );
        final DataSource ds = mock( DataSource.class );
        when( ds.getConnection() ).thenReturn( conn );

        assertNull( new PageCentroidLoader( ds, "m" ).load(), "a timed-out load reports failure, it does not hang" );
        verify( ps ).setQueryTimeout( intThat( t -> t > 0 && t <= 300 ) );
    }

    @Test
    void aSuccessfulLoadCarriesTheTimeoutToo() throws Exception {
        final ResultSet rs = mock( ResultSet.class );
        when( rs.next() ).thenReturn( false );
        final PreparedStatement ps = mock( PreparedStatement.class );
        when( ps.executeQuery() ).thenReturn( rs );
        final Connection conn = mock( Connection.class );
        when( conn.prepareStatement( anyString() ) ).thenReturn( ps );
        final DataSource ds = mock( DataSource.class );
        when( ds.getConnection() ).thenReturn( conn );

        new PageCentroidLoader( ds, "m" ).load();
        verify( ps ).setQueryTimeout( intThat( t -> t > 0 && t <= 300 ) );
    }
}
