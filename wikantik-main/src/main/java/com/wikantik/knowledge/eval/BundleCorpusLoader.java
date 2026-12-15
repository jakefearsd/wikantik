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
package com.wikantik.knowledge.eval;

import com.wikantik.api.eval.BundleCategory;
import com.wikantik.api.eval.BundleEvalQuestion;
import com.wikantik.api.eval.GoldSection;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Loads the frozen evaluation corpus CSV into {@link BundleEvalQuestion}s.
 * Rows sharing {@code query_id} form one question; {@code gold_heading_path}
 * is '{@code >}'-separated. Comment ({@code #}) and header lines are skipped. Fields may be
 * RFC-4180 quoted (a quoted field may hold commas, and {@code ""} is one quote); a row of an
 * {@link BundleCategory#ABSENT} question has empty gold columns and yields an empty gold list.
 */
public final class BundleCorpusLoader {

    private BundleCorpusLoader() {}

    private record Row( String queryId, String query, BundleCategory category, GoldSection gold ) {}

    public static List< BundleEvalQuestion > load( final Path csv ) {
        try ( Reader r = Files.newBufferedReader( csv ) ) {
            return parse( r );
        } catch ( final IOException e ) {
            throw new UncheckedIOException( "Cannot read corpus: " + csv, e );
        }
    }

    public static List< BundleEvalQuestion > parse( final Reader reader ) {
        final Map< String, List< Row > > byId = new LinkedHashMap<>();
        try ( BufferedReader br = new BufferedReader( reader ) ) {
            String line;
            int lineNo = 0;
            while ( ( line = br.readLine() ) != null ) {
                lineNo++;
                final String trimmed = line.strip();
                if ( trimmed.isEmpty() || trimmed.startsWith( "#" ) ) continue;
                if ( trimmed.startsWith( "query_id," ) ) continue; // header
                final Row row = parseRow( trimmed, lineNo );
                byId.computeIfAbsent( row.queryId(), k -> new ArrayList<>() ).add( row );
            }
        } catch ( final IOException e ) {
            throw new UncheckedIOException( "Error parsing corpus", e );
        }

        final List< BundleEvalQuestion > out = new ArrayList<>( byId.size() );
        for ( final Map.Entry< String, List< Row > > e : byId.entrySet() ) {
            final List< Row > rows = e.getValue();
            final Row first = rows.get( 0 );
            final List< GoldSection > golds = new ArrayList<>( rows.size() );
            for ( final Row row : rows ) {
                if ( row.gold() != null ) golds.add( row.gold() );
            }
            out.add( new BundleEvalQuestion( first.queryId(), first.query(), first.category(), golds ) );
        }
        return out;
    }

    private static Row parseRow( final String line, final int lineNo ) {
        final List< String > c = splitFields( line, lineNo );
        if ( c.size() < 5 ) {
            throw new IllegalArgumentException( "Malformed corpus row at line " + lineNo
                + " (need >=5 columns): " + line );
        }
        final BundleCategory cat;
        try {
            cat = BundleCategory.valueOf( c.get( 2 ).strip().toUpperCase( Locale.ROOT ) );
        } catch ( final IllegalArgumentException ex ) {
            throw new IllegalArgumentException( "Unknown category '" + c.get( 2 ) + "' at line " + lineNo
                + ": " + line, ex );
        }
        final String canonicalId = c.get( 3 ).strip();
        final List< String > headingPath = new ArrayList<>();
        for ( final String h : c.get( 4 ).strip().split( ">" ) ) {
            if ( !h.isBlank() ) headingPath.add( h.strip() );
        }
        final GoldSection gold;
        if ( cat == BundleCategory.ABSENT ) {
            if ( !canonicalId.isEmpty() || !headingPath.isEmpty() ) {
                throw new IllegalArgumentException( "ABSENT row at line " + lineNo + " must have empty gold columns: " + line );
            }
            gold = null;
        } else {
            if ( canonicalId.isEmpty() ) {
                throw new IllegalArgumentException( "Row at line " + lineNo + " has no gold_canonical_id and is not ABSENT: " + line );
            }
            gold = new GoldSection( canonicalId, headingPath );
        }
        return new Row( c.get( 0 ).strip(), c.get( 1 ).strip(), cat, gold );
    }

    /** Splits one line on commas, honouring RFC-4180 quoting; an unbalanced quote names the line. */
    static List< String > splitFields( final String line, final int lineNo ) {
        final List< String > out = new ArrayList<>();
        final StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for ( int i = 0; i < line.length(); i++ ) {
            final char ch = line.charAt( i );
            if ( inQuotes ) {
                if ( ch == '"' ) {
                    if ( i + 1 < line.length() && line.charAt( i + 1 ) == '"' ) {
                        cur.append( '"' );
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    cur.append( ch );
                }
            } else if ( ch == '"' ) {
                inQuotes = true;
            } else if ( ch == ',' ) {
                out.add( cur.toString() );
                cur.setLength( 0 );
            } else {
                cur.append( ch );
            }
        }
        if ( inQuotes ) {
            throw new IllegalArgumentException( "Unbalanced quote at line " + lineNo + ": " + line );
        }
        out.add( cur.toString() );
        return out;
    }
}
