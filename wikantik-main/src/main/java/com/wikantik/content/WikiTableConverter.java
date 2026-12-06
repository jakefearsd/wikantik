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
package com.wikantik.content;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Legacy-wiki table rows to Markdown tables. Split out of {@link WikiToMarkdownConverter}: the caller owns the
 * row buffer and the "has a header row" flag; this class decides which lines are rows and renders the buffer.
 */
final class WikiTableConverter {

    private static final Pattern TABLE_HEADER = Pattern.compile( "^\\|\\|(.*)$" );
    private static final Pattern TABLE_ROW = Pattern.compile( "^\\|(.*)$" );

    private WikiTableConverter() {
    }

    /** True when the line is a {@code ||} header row. */
    static boolean isHeaderRow( final String line ) {
        return TABLE_HEADER.matcher( line ).matches();
    }

    /**
     * Tries to accumulate the line into the table buffer. Returns true if the line
     * was consumed as a table row (header or data).
     */
    static boolean tryAccumulate( final String line, final List<String[]> tableBuffer ) {
        final Matcher headerMatch = TABLE_HEADER.matcher( line );
        if( headerMatch.matches() ) {
            tableBuffer.add( splitTableCells( headerMatch.group( 1 ), true ) );
            return true;
        }

        final Matcher rowMatch = TABLE_ROW.matcher( line );
        if( !tableBuffer.isEmpty() && rowMatch.matches() ) {
            tableBuffer.add( splitTableCells( rowMatch.group( 1 ), false ) );
            return true;
        }

        // Start of a new table with a data row (no header)
        if( rowMatch.matches() && line.startsWith( "|" ) && !line.startsWith( "||" ) ) {
            tableBuffer.add( splitTableCells( rowMatch.group( 1 ), false ) );
            return true;
        }

        return false;
    }

    /**
     * Splits a wiki table row into individual cell values.
     */
    private static String[] splitTableCells( final String rowContent, final boolean isHeader ) {
        // For header rows, cells are separated by ||
        // For data rows, cells are separated by |
        String content = rowContent;

        // Remove trailing separator if present
        if( isHeader && content.endsWith( "||" ) ) {
            content = content.substring( 0, content.length() - 2 );
        } else if( !isHeader && content.endsWith( "|" ) ) {
            content = content.substring( 0, content.length() - 1 );
        }

        final String[] cells;
        if( isHeader ) {
            cells = content.split( "\\|\\|" );
        } else {
            cells = content.split( "\\|" );
        }

        // Trim and apply inline conversions to each cell
        for( int i = 0; i < cells.length; i++ ) {
            cells[i] = WikiInlineConverter.convert( cells[i].trim() );
        }
        return cells;
    }

    /**
     * Flushes the accumulated table buffer as a Markdown table.
     */
    static void flush( final StringBuilder result, final List<String[]> rows,
                                    final boolean hasHeaderRow ) {
        if( rows.isEmpty() ) return;

        // Determine maximum column count
        int maxCols = 0;
        for( final String[] row : rows ) {
            maxCols = Math.max( maxCols, row.length );
        }

        if( hasHeaderRow ) {
            // First row is the header
            appendTableRow( result, rows.get( 0 ), maxCols );
            // Separator row
            result.append('|');
            for( int c = 0; c < maxCols; c++ ) {
                result.append( " --- |" );
            }
            result.append( '\n' );
            // Data rows
            for( int r = 1; r < rows.size(); r++ ) {
                appendTableRow( result, rows.get( r ), maxCols );
            }
        } else {
            // No header — create an empty header row
            result.append('|');
            for( int c = 0; c < maxCols; c++ ) {
                result.append( "   |" );
            }
            result.append( '\n' );
            result.append('|');
            for( int c = 0; c < maxCols; c++ ) {
                result.append( " --- |" );
            }
            result.append( '\n' );
            for( final String[] row : rows ) {
                appendTableRow( result, row, maxCols );
            }
        }
    }

    private static void appendTableRow( final StringBuilder sb, final String[] cells, final int maxCols ) {
        sb.append( "| " );
        for( int c = 0; c < maxCols; c++ ) {
            if( c < cells.length ) {
                sb.append( cells[c] );
            }
            sb.append( " | " );
        }
        sb.append( '\n' );
    }
}
