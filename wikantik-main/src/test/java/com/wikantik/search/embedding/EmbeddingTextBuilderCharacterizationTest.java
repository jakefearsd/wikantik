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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins {@link EmbeddingTextBuilder#forDocument(EmbeddingTextBuilder.PageContext, List, String)} byte-for-byte
 * against a frozen copy of its original implementation across the full cross product of
 * null/blank/padded/normal inputs. The string is embedded into every chunk vector, so any drift silently
 * invalidates stored embeddings.
 */
class EmbeddingTextBuilderCharacterizationTest {

    private static final String SEP = " > ";

    private static final String[] FIELD = { null, "", "   ", "\t\n", "T", "  Padded Title  ", "a | b" };
    private static final String[] BODY = { null, "", "body", "  body with space \n", "line1\nline2" };

    private static final List< List< String > > PATHS = Arrays.asList(
        null,
        List.of(),
        Arrays.asList( ( String ) null ),
        List.of( "" ),
        List.of( "  " ),
        List.of( "H1" ),
        List.of( " H1 ", "H2" ),
        Arrays.asList( "A", null, "", "  ", "B" ),
        Arrays.asList( null, "A" ),
        List.of( "A", "B", "C" ) );

    @Test
    void forDocumentMatchesFrozenReferenceForAllCombinations() {
        int n = 0;
        final List< EmbeddingTextBuilder.PageContext > ctxs = new ArrayList<>();
        ctxs.add( null );
        for( final String t : FIELD ) {
            for( final String c : FIELD ) {
                for( final String s : FIELD ) {
                    ctxs.add( new EmbeddingTextBuilder.PageContext( t, c, s ) );
                }
            }
        }
        for( final EmbeddingTextBuilder.PageContext ctx : ctxs ) {
            for( final List< String > path : PATHS ) {
                for( final String body : BODY ) {
                    assertEquals( reference( ctx, path, body ), EmbeddingTextBuilder.forDocument( ctx, path, body ),
                        "ctx=" + ctx + " path=" + path + " body=" + body );
                    n++;
                }
            }
        }
        assertEquals( ( 1 + 7 * 7 * 7 ) * PATHS.size() * BODY.length, n );
    }

    // ---- frozen copy of the original implementation ----

    private static String reference( final EmbeddingTextBuilder.PageContext ctx, final List< String > headingPath,
                                     final String body ) {
        final List< String > inline = new ArrayList<>();
        if( ctx != null && notBlank( ctx.title() ) )   inline.add( "Page: " + ctx.title().strip() );
        if( ctx != null && notBlank( ctx.cluster() ) ) inline.add( "Cluster: " + ctx.cluster().strip() );
        final String section = joinHeadings( headingPath );
        if( !section.isEmpty() )                       inline.add( "Section: " + section );

        final StringBuilder header = new StringBuilder( String.join( " | ", inline ) );
        if( ctx != null && notBlank( ctx.summary() ) ) {
            if( header.length() > 0 ) header.append( '\n' );
            header.append( "Summary: " ).append( ctx.summary().strip() );
        }
        if( header.length() == 0 ) {
            return body == null ? "" : body;
        }
        header.append( "\n\n" );
        if( body != null ) header.append( body );
        return header.toString();
    }

    private static boolean notBlank( final String s ) { return s != null && !s.isBlank(); }

    private static String joinHeadings( final List< String > headingPath ) {
        if( headingPath == null || headingPath.isEmpty() ) return "";
        final StringBuilder sb = new StringBuilder();
        boolean first = true;
        for( final String h : headingPath ) {
            if( h == null || h.isBlank() ) continue;
            if( !first ) sb.append( SEP );
            sb.append( h.strip() );
            first = false;
        }
        return sb.toString();
    }
}
