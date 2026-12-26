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
package com.wikantik.markdown.extensions.fences;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.vladsch.flexmark.ast.FencedCodeBlock;
import com.vladsch.flexmark.parser.Parser;
import com.vladsch.flexmark.util.ast.Node;
import com.wikantik.parser.markdown.MarkdownDocument;
import com.wikantik.testing.Fuzz;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Tabs count as indent to the next multiple of 4 columns (CommonMark), so the scanner must see what Flexmark sees (BH-A11). */
class RenderedFenceScannerTabTest {

    private static List< String > flexmarkFences( final String md ) {
        final List< String > out = new ArrayList<>();
        collect( Parser.builder( MarkdownDocument.structuralOptions() ).build().parse( md ), out );
        return out;
    }

    private static void collect( final Node n, final List< String > out ) {
        for ( Node c = n.getFirstChild(); c != null; c = c.getNext() ) {
            if ( c instanceof FencedCodeBlock f ) {
                out.add( FenceInfo.parse( f.getInfo().toString() ).language() + "|" + f.getContentChars() );
            } else {
                collect( c, out );
            }
        }
    }

    private static List< String > scanned( final String md ) {
        return RenderedFenceScanner.scan( md ).stream().map( f -> f.info().language() + "|" + f.source() ).toList();
    }

    @ParameterizedTest
    @ValueSource( strings = {
        "\t```mermaid\nA-->B\n```\n",                  // a tab is 4 columns: indented code, not an opener
        "  \t```mermaid\nA-->B\n```\n",                // two spaces and a tab reach column 4 as well
        " \t```mermaid\nA-->B\n```\n",
        "```mermaid\nA-->B\n\t```\n",                  // a tab-indented line cannot close the fence
        "```mermaid\n\tA-->B\n```\n",                  // content keeps its tab
        "- a\n\t```mermaid\nA-->B\n\t```\n",           // a tab continues the list item (4 columns >= 2)
        "-\t```mermaid\nA-->B\n```\n",                 // a tab after the marker
        "- \t```mermaid\nA-->B\n```\n",
        "- ```mermaid\n\tA-->B\n  ```\n",              // tab-indented content in an item fence
        ">\t```mermaid\n>\tA-->B\n>\t```\n",           // a tab after the quote marker
        "1.\t```mermaid\nA-->B\n```\n",
        "- a\n\t\t```mermaid\nA-->B\n```\n",
        "- a\n  \t```mermaid\nA-->B\n```\n",
        // the item that closes a quote starts its own paragraph, so the "-" below it underlines a heading, not a nested item
        "> a\n- text\n  - \n    ```mermaid\n  A-->B\n    ```\n",
        // Flexmark: any ordered number interrupts the paragraph an item opens with, but no other paragraph
        "- text\n  2. ```mermaid\n     A-->B\n     ```\n",
        "> a\n- text\n  2. ```mermaid\n     A-->B\n     ```\n",
        "- text\n\n  more\n  2. ```mermaid\n     A-->B\n     ```\n",
        "text\n2. ```mermaid\n   A-->B\n   ```\n",
        "- \n  text\n  2. ```mermaid\n     A-->B\n     ```\n",
        "- \ntext\n2. ```mermaid\n   A-->B\n   ```\n",     // the text is outside the empty item
        "  >  A-->B\n-  text\n   - \n\t\t>  ~~~mermaid\n\t  ```\n\t  ~~~mermaid\n",
    } )
    void scannerAgreesWithFlexmark( final String md ) {
        assertEquals( flexmarkFences( md ), scanned( md ), md.replace( "\t", "\\t" ) );
    }

    /**
     * A document whose leading tabs are written as their columns is the same document to CommonMark. Wherever the
     * scanner agrees with Flexmark on that spaces-only form (other differences are tracked separately), it must
     * agree on the tabbed form too. A tab after a quote marker is not generated: Flexmark keeps or strips it by rules of its own.
     */
    @Test
    void generatedTabbedDocumentsAgreeWithFlexmarkWhereTheirColumnFormDoes() {
        final String[] indents = { "", " ", "  ", "   ", "\t", " \t", "  \t", "\t\t" };
        final String[] markers = { "", "", "- ", "-\t", "1. ", "> ", ">" };
        final String[] bodies = { "```mermaid", "```", "A-->B", "text", "", "~~~mermaid", "<div>" };
        final Random rnd = new Random( Fuzz.seed( 1109L ) );
        final int cases = Fuzz.cases( 20_000 );
        final List< String > bad = new ArrayList<>();
        for ( int i = 0; i < cases; i++ ) {
            final StringBuilder md = new StringBuilder();
            final StringBuilder columns = new StringBuilder();
            final int n = 2 + rnd.nextInt( 5 );
            for ( int l = 0; l < n; l++ ) {
                final String line = indents[ rnd.nextInt( indents.length ) ] + markers[ rnd.nextInt( markers.length ) ]
                        + indents[ rnd.nextInt( 3 ) ] + bodies[ rnd.nextInt( bodies.length ) ];
                md.append( line ).append( '\n' );
                columns.append( FenceLines.expandTabs( line, Integer.MAX_VALUE, true ) ).append( '\n' );
            }
            final String doc = md.toString();
            if ( flexmarkFences( columns.toString() ).equals( scanned( columns.toString() ) )
                    && !flexmarkFences( doc ).equals( scanned( doc ) ) ) {
                bad.add( doc.replace( "\t", "\\t" ).replace( "\n", "\\n" ) );
            }
        }
        assertEquals( 0, bad.size(), bad.size() + " of " + cases + " disagree, e.g. " + bad.stream().sorted( java.util.Comparator.comparingInt( String::length ) ).limit( 12 ).toList()
                + " " + Fuzz.reproduce() );
    }
}
