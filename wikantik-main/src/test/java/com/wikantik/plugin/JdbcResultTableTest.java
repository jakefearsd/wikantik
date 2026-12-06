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
package com.wikantik.plugin;

import org.junit.jupiter.api.Test;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JdbcResultTableTest {

    private static int count( final String haystack, final String needle ) {
        int n = 0;
        for ( int i = haystack.indexOf( needle ); i >= 0; i = haystack.indexOf( needle, i + 1 ) ) {
            n++;
        }
        return n;
    }

    private static ResultSet resultSet( final String[] labels, final String[][] rows ) throws SQLException {
        final ResultSet rs = mock( ResultSet.class );
        final ResultSetMetaData md = mock( ResultSetMetaData.class );
        when( rs.getMetaData() ).thenReturn( md );
        when( md.getColumnCount() ).thenReturn( labels.length );
        for ( int c = 0; c < labels.length; c++ ) {
            when( md.getColumnLabel( c + 1 ) ).thenReturn( labels[ c ] );
        }
        final int[] cursor = { -1 };
        when( rs.next() ).thenAnswer( inv -> ++cursor[ 0 ] < rows.length );
        when( rs.getString( 1 ) ).thenAnswer( inv -> rows[ cursor[ 0 ] ][ 0 ] );
        when( rs.getString( 2 ) ).thenAnswer( inv -> rows[ cursor[ 0 ] ][ 1 ] );
        return rs;
    }

    @Test
    void rendersHeaderAndRows() throws SQLException {
        final String html = JdbcResultTable.render(
            resultSet( new String[] { "id", "name" }, new String[][] { { "1", "alpha" }, { "2", "beta" } } ), true );
        assertTrue( html.contains( "wikitable jdbc-table" ), html );
        assertTrue( html.contains( "<thead>" ), html );
        assertEquals( 2, count( html, "<th>" ), html );
        assertTrue( html.contains( "<th>id</th>" ) && html.contains( "<th>name</th>" ), html );
        assertEquals( 4, count( html, "<td>" ), html );
        assertEquals( 3, count( html, "<tr>" ), html );   // header + 2 data rows
        assertTrue( html.indexOf( "alpha" ) < html.indexOf( "beta" ), html );
        assertFalse( html.contains( "No results" ), html );
    }

    @Test
    void headerOmittedWhenNotRequested() throws SQLException {
        final String html = JdbcResultTable.render(
            resultSet( new String[] { "id", "name" }, new String[][] { { "1", "alpha" } } ), false );
        assertFalse( html.contains( "<thead>" ), html );
        assertFalse( html.contains( "<th>" ), html );
        assertEquals( 2, count( html, "<td>" ), html );
    }

    @Test
    void cellMarkupIsHtmlEscaped() throws SQLException {
        final String html = JdbcResultTable.render(
            resultSet( new String[] { "a", "b" }, new String[][] { { "<script>&\"", "ok" } } ), true );
        assertFalse( html.contains( "<script>" ), html );
        assertTrue( html.contains( "&lt;script&gt;&amp;" ), html );
    }

    @Test
    void nullCellRendersEmpty() throws SQLException {
        final String html = JdbcResultTable.render(
            resultSet( new String[] { "a", "b" }, new String[][] { { null, "x" } } ), false );
        assertEquals( 2, count( html, "<td" ), html );
        assertTrue( html.contains( "x" ), html );
        assertFalse( html.contains( "null" ), html );
    }

    @Test
    void emptyResultSetShowsNoResultsRowSpanningColumns() throws SQLException {
        final String html = JdbcResultTable.render(
            resultSet( new String[] { "id", "name" }, new String[][] {} ), true );
        assertTrue( html.contains( "No results" ), html );
        assertTrue( html.contains( "colspan=\"2\"" ), html );
        assertTrue( html.contains( "jdbc-no-results" ), html );
    }
}
