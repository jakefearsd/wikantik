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
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Flexmark makes a whitespace-only line inside a list-item fence an empty line, but keeps its whitespace in a fence
 * at the top level or in a blockquote; the scanner's source must match (BH-A11).
 */
class RenderedFenceScannerBlankLineTest {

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

    @ParameterizedTest
    @ValueSource( strings = {
        "- ```mermaid\n  A\n    \n  B\n  ```\n",           // more spaces than the item's indent
        "- ```mermaid\n  A\n \n  B\n  ```\n",             // fewer
        "1. ```mermaid\n   A\n      \n   B\n   ```\n",
        "- ```mermaid\n  A\n  \t\n  B\n  ```\n",          // a tab in the blank line
        "- a\n  - ```mermaid\n    A\n        \n    B\n    ```\n",
        "```mermaid\nA\n    \nB\n```\n",                  // top level: whitespace kept
        "> ```mermaid\n> A\n>     \n> B\n> ```\n",        // blockquote: kept
        "  ```mermaid\n  A\n      \n  B\n  ```\n",
    } )
    void scannerAgreesWithFlexmark( final String md ) {
        final List< String > got = RenderedFenceScanner.scan( md ).stream()
                .map( f -> f.info().language() + "|" + f.source() ).toList();
        assertEquals( flexmarkFences( md ), got, md.replace( "\t", "\\t" ) );
    }
}
