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

import com.wikantik.util.XHTML;
import com.wikantik.util.XhtmlUtil;
import org.jdom2.Element;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;

/**
 * Renders a {@link ResultSet} as the HTML table {@link JDBCPlugin} returns. Cell text goes through JDOM, so values
 * are escaped on serialization. It only reads the result set: opening connections and statements stays in
 * {@link JDBCPlugin}.
 */
final class JdbcResultTable {

    private JdbcResultTable() {
    }

    /**
     * Builds an HTML table from a ResultSet using JDOM.
     *
     * @param rs         the open result set, positioned before its first row
     * @param showHeader whether to emit a header row of column labels
     * @return serialized table markup
     * @throws SQLException if reading the result set fails
     */
    static String render( final ResultSet rs, final boolean showHeader ) throws SQLException {
        final ResultSetMetaData metaData = rs.getMetaData();
        final int columnCount = metaData.getColumnCount();

        final Element table = XhtmlUtil.element( XHTML.table );
        table.setAttribute( XHTML.ATTR_class, "wikitable jdbc-table" );

        // Add header row
        if ( showHeader ) {
            final Element thead = XhtmlUtil.element( XHTML.thead );
            final Element headerRow = XhtmlUtil.element( XHTML.tr );

            for ( int i = 1; i <= columnCount; i++ ) {
                final Element th = XhtmlUtil.element( XHTML.th, metaData.getColumnLabel( i ) );
                headerRow.addContent( th );
            }

            thead.addContent( headerRow );
            table.addContent( thead );
        }

        // Add data rows
        final Element tbody = XhtmlUtil.element( XHTML.tbody );
        int rowCount = 0;

        while ( rs.next() ) {
            final Element row = XhtmlUtil.element( XHTML.tr );

            for ( int i = 1; i <= columnCount; i++ ) {
                String value = rs.getString( i );
                if ( value == null ) {
                    value = "";
                }
                final Element td = XhtmlUtil.element( XHTML.td, value );
                row.addContent( td );
            }

            tbody.addContent( row );
            rowCount++;
        }

        table.addContent( tbody );

        // Add "no results" message if empty
        if ( rowCount == 0 ) {
            final Element row = XhtmlUtil.element( XHTML.tr );
            final Element td = XhtmlUtil.element( XHTML.td, "No results" );
            td.setAttribute( XHTML.ATTR_colspan, String.valueOf( columnCount > 0 ? columnCount : 1 ) );
            td.setAttribute( XHTML.ATTR_class, "jdbc-no-results" );
            row.addContent( td );
            tbody.addContent( row );
        }

        return XhtmlUtil.serialize( table );
    }
}
